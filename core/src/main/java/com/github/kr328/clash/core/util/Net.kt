package com.github.kr328.clash.core.util

import java.net.InetAddress
import java.net.InetSocketAddress

fun parseInetSocketAddress(address: String): InetSocketAddress {
    val trimmed = address.trim()
    if (trimmed.startsWith("[")) {
        val closeBracket = trimmed.indexOf(']')
        if (closeBracket > 1 && closeBracket + 2 <= trimmed.length && trimmed[closeBracket + 1] == ':') {
            val host = trimmed.substring(1, closeBracket)
            val port = trimmed.substring(closeBracket + 2).toIntOrNull() ?: 0
            return InetSocketAddress(InetAddress.getByName(host), port)
        }
    }
    val colonIdx = trimmed.lastIndexOf(':')
    if (colonIdx > 0) {
        val host = trimmed.substring(0, colonIdx)
        val port = trimmed.substring(colonIdx + 1).toIntOrNull() ?: 0
        return InetSocketAddress(InetAddress.getByName(host), port)
    }
    return InetSocketAddress(InetAddress.getByName(trimmed), 0)
}