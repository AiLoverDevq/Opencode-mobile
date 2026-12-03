package dev.openport.harness.engine

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI

/** Deny fixo de rede: só HTTPS público. Endereços literais são checados sem DNS; o fetcher checa após resolver. */
public object UrlPolicy {
    public fun check(url: String): URI {
        val uri = try { URI(url) } catch (e: Exception) { throw PolicyViolation("invalid_url", "URL inválida: ${e.message}") }
        if (!"https".equals(uri.scheme, ignoreCase = true)) throw PolicyViolation("network_denied", "Só HTTPS é permitido.")
        if (uri.rawUserInfo != null) throw PolicyViolation("network_denied", "URL com credenciais não é permitida.")
        val host = uri.host?.lowercase()?.trimEnd('.') ?: throw PolicyViolation("invalid_url", "URL sem host.")
        if (uri.port != -1 && uri.port != 443) throw PolicyViolation("network_denied", "Porta não permitida: ${uri.port}")
        if (host == "localhost" || PRIVATE_SUFFIXES.any { host.endsWith(it) } || !host.contains('.') && !host.contains(':')) {
            throw PolicyViolation("network_denied", "Host local ou privado não é permitido: $host")
        }
        literalAddress(host)?.let { if (isPrivate(it)) throw PolicyViolation("network_denied", "Endereço privado não é permitido: $host") }
        return uri
    }

    public fun isPrivate(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress
        ) return true
        val b = address.address
        return when (address) {
            is Inet4Address -> {
                val a0 = b[0].toInt() and 0xff
                val a1 = b[1].toInt() and 0xff
                a0 == 0 || (a0 == 100 && a1 in 64..127) || (a0 == 192 && a1 == 0 && (b[2].toInt() and 0xff) == 0) || a0 >= 224
            }
            is Inet6Address -> (b[0].toInt() and 0xfe) == 0xfc || isMappedPrivate(b)
            else -> true
        }
    }

    private fun isMappedPrivate(b: ByteArray): Boolean {
        val mapped = (0..9).all { b[it].toInt() == 0 } && (b[10].toInt() and 0xff) == 0xff && (b[11].toInt() and 0xff) == 0xff
        return mapped && isPrivate(InetAddress.getByAddress(b.copyOfRange(12, 16)))
    }

    private fun literalAddress(host: String): InetAddress? {
        val h = host.removePrefix("[").removeSuffix("]")
        val v4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
        return when {
            v4.matches(h) -> InetAddress.getByAddress(h.split('.').map { it.toInt().also { n -> if (n > 255) throw PolicyViolation("invalid_url", "IP inválido") }.toByte() }.toByteArray())
            h.contains(':') -> try { InetAddress.getByName(h) } catch (_: Exception) { throw PolicyViolation("invalid_url", "IPv6 inválido") }
            // Formas numéricas alternativas (decimal, hexadecimal) são recusadas por segurança.
            Regex("^(0x[0-9a-f]+|\\d+)(\\.(0x[0-9a-f]+|\\d+))*$").matches(h) -> throw PolicyViolation("network_denied", "Endereço numérico não canônico.")
            else -> null
        }
    }

    private val PRIVATE_SUFFIXES = listOf(".localhost", ".local", ".internal", ".lan", ".home.arpa")
}
