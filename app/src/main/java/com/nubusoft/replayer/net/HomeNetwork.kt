// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.net

import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException

/**
 * Whether [host], a name or an address, is of the home network or of this device (standard F175): any of its addresses is private, loopback
 * or link-local. One that isn't known here is nowhere, and connecting to it fails by itself. Blocking: it asks the network, and the
 * connection that follows has the same answer, as the system keeps it a moment.
 */
fun isAtHome(host: String): Boolean =
    host.isNotEmpty() && try { InetAddress.getAllByName(host).any(::isHome) } catch (_: UnknownHostException) { false }

internal fun isHome(a: InetAddress) = a.isSiteLocalAddress || a.isLoopbackAddress || a.isLinkLocalAddress || a.isAnyLocalAddress ||
    // fc00::/7, the private ones of IPv6, which Java doesn't tell.
    a is Inet6Address && a.address[0].toInt() and 0xFE == 0xFC
