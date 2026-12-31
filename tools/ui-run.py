#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright the Replayer authors
"""Runs a list of steps on an Android device over adb, with nobody in the loop.

    tools/ui-run.py <serial> <steps file> <output folder>

After every step it saves the screen's picture and its texts (NNN.png, NNN.txt) and writes one line to run.log. It stops at the first step
that fails, exit code 1, and prints that step, the texts then on screen and the picture's path; when all pass it prints the last screen.
The pictures are for looking at afterwards: the last one, or the one of the failure.

A step is one line; # starts a comment:
    key NAME [N]          a key event, N times (DPAD_DOWN, DPAD_CENTER, BACK, HOME ...)
    launch PACKAGE        opens the app as a TV's launcher does, else as a phone's
    stop PACKAGE          force-stops it
    wait SECONDS REGEX    until a text on screen matches, or fails after that long
    gone SECONDS REGEX    until no text matches
    expect REGEX          a text matches now
    absent REGEX          no text matches now
    focus REGEX           the focused element, or a text inside it, matches now
    sleep SECONDS
    shell COMMAND         adb shell COMMAND, failing if it does
    type TEXT             typed into the focused field (no secrets: it is logged)
    log SECONDS REGEX     until a line of the device's log, since the run began, matches
    nolog REGEX           no line of the log since the run began matches

The device's log of the whole run is in logcat.txt. LOG=<regex> in the environment says which of its lines are worth printing when a step
fails (default: replayer, a crash, a system error).
"""
import os, re, subprocess, sys, time, pathlib, xml.etree.ElementTree as ET

def main():
    if len(sys.argv) != 4: sys.exit(__doc__)
    serial, steps, out = sys.argv[1], pathlib.Path(sys.argv[2]), pathlib.Path(sys.argv[3])
    out.mkdir(parents=True, exist_ok=True)
    adb = ["adb", "-s", serial]
    def sh(*a, timeout=60): return subprocess.run(adb + ["shell", *a], capture_output=True, text=True, timeout=timeout)
    def screen():
        """(texts, focused texts); empty while the screen can't be read, as during an animation."""
        for _ in range(4):
            try: r = subprocess.run(adb + ["exec-out", "uiautomator", "dump", "/dev/tty"], capture_output=True, timeout=30)
            except subprocess.TimeoutExpired: continue
            x = r.stdout.decode("utf-8", "replace"); i, j = x.find("<?xml"), x.rfind("</hierarchy>")
            if i >= 0 and j > i:
                try: root = ET.fromstring(x[i:j + 12])
                except ET.ParseError: root = None
                if root is not None:
                    words = lambda n: [v for e in n.iter("node") for v in (e.get("text"), e.get("content-desc")) if v]
                    return words(root), [w for e in root.iter("node") if e.get("focused") == "true" for w in words(e)]
            time.sleep(0.3)
        return [], []
    def until(seconds, test):
        end = time.monotonic() + float(seconds)
        while True:
            texts, focused = screen()
            if test(texts): return True
            if time.monotonic() >= end: return False
            time.sleep(0.4)
    def any_match(rx, texts): return any(re.search(rx, t, re.I) for t in texts)
    subprocess.run(adb + ["logcat", "-c"], timeout=30)
    cat = subprocess.Popen(adb + ["logcat", "-v", "time"], stdout=open(out / "logcat.txt", "wb"), stderr=subprocess.DEVNULL)
    def logged(): return (out / "logcat.txt").read_text("utf-8", "replace").splitlines()
    worth = os.environ.get("LOG", r"replayer|AndroidRuntime|FATAL|ANR in|PackageInstaller.*(fail|error)")
    def tail(): return "\n".join(re.sub(r"https?://\S+", "<url>", l)[:220] for l in [l for l in logged() if re.search(worth, l, re.I) and not re.search(r"uiautomator|RuntimeInit|boot image|lock profiling|Shutting down VM", l)][-25:])
    log = open(out / "run.log", "w")
    lines = [(n, l.strip()) for n, l in enumerate(steps.read_text().splitlines(), 1) if l.strip() and not l.strip().startswith("#")]
    began = time.monotonic(); failed = None
    for i, (n, line) in enumerate(lines, 1):
        cmd, _, arg = line.partition(" "); arg = arg.strip(); t0 = time.monotonic(); ok = True; why = ""
        try:
            if cmd == "key":
                name, _, times = arg.partition(" ")
                for _ in range(int(times or 1)): ok = ok and sh("input", "keyevent", name if name.isdigit() or name.startswith("KEYCODE_") else "KEYCODE_" + name).returncode == 0
            elif cmd == "launch":
                r = sh("monkey", "-p", arg, "-c", "android.intent.category.LEANBACK_LAUNCHER", "1")
                if "No activities found" in r.stdout + r.stderr or r.returncode: r = sh("monkey", "-p", arg, "-c", "android.intent.category.LAUNCHER", "1")
                ok = r.returncode == 0 and "No activities found" not in r.stdout + r.stderr
            elif cmd == "stop": ok = sh("am", "force-stop", arg).returncode == 0
            elif cmd == "wait": s, _, rx = arg.partition(" "); ok = until(s, lambda t: any_match(rx, t)); why = "never appeared"
            elif cmd == "gone": s, _, rx = arg.partition(" "); ok = until(s, lambda t: bool(t) and not any_match(rx, t)); why = "still there"
            elif cmd == "expect": ok = any_match(arg, screen()[0]); why = "not on screen"
            elif cmd == "absent": t = screen()[0]; ok = bool(t) and not any_match(arg, t); why = "on screen"
            elif cmd == "focus": ok = any_match(arg, screen()[1]); why = "not focused"
            elif cmd == "sleep": time.sleep(float(arg))
            elif cmd == "shell": r = sh(arg, timeout=300); ok = r.returncode == 0; why = (r.stderr or r.stdout).strip()[-200:]
            elif cmd == "log":
                s, _, rx = arg.partition(" "); end = time.monotonic() + float(s); why = "never logged"
                while not (ok := any(re.search(rx, l, re.I) for l in logged())) and time.monotonic() < end: time.sleep(0.4)
            elif cmd == "nolog": ok = not any(re.search(arg, l, re.I) for l in logged()); why = "was logged"
            elif cmd == "type": ok = sh("input", "text", arg.replace(" ", "%s")).returncode == 0
            else: ok = False; why = "unknown step"
        except subprocess.TimeoutExpired: ok = False; why = "adb didn't answer"
        if cmd in ("key", "launch", "stop", "type"): time.sleep(0.5)
        png = out / f"{i:03d}.png"
        # A busy device may not answer in time: the step is judged by its own command, with no picture of it.
        with open(png, "wb") as f:
            try: subprocess.run(adb + ["exec-out", "screencap", "-p"], stdout=f, timeout=30)
            except subprocess.TimeoutExpired: pass
        texts, focused = screen()
        (out / f"{i:03d}.txt").write_text("\n".join(texts) + "\n--focused--\n" + "\n".join(focused) + "\n")
        log.write(f"{i:03d} {'ok  ' if ok else 'FAIL'} {int((time.monotonic() - t0) * 1000):6d} ms  line {n}: {line}{'' if ok else '  (' + why + ')'}\n"); log.flush()
        if not ok: failed = (i, n, line, why, texts, focused, png); break
    total = time.monotonic() - began; time.sleep(0.5); cat.terminate()
    if failed:
        i, n, line, why, texts, focused, png = failed
        print(f"FAILED at step {i} of {len(lines)} (line {n}) after {total:.0f} s: {line}  ({why})\non screen: {' | '.join(texts)[:1500]}\nfocused: {' | '.join(focused)[:300]}\npicture: {png}\nlog: {out / 'run.log'}\ndevice log, last lines worth reading:\n{tail()}")
        sys.exit(1)
    print(f"all {len(lines)} steps passed in {total:.0f} s\nlast screen: {' | '.join(texts)[:1500]}\nfocused: {' | '.join(focused)[:300]}\npicture: {png}\nlog: {out / 'run.log'}")

main()
