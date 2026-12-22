package com.v2ray.ang.handler

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.v2ray.ang.util.JsonUtil

/**
 * FenixVPN Lite no trae geoip.dat ni geosite.dat (ahorran ~28 MB de almacenamiento y la RAM que
 * Xray usa al cargarlos). Antes de arrancar el núcleo, las reglas que los usan se reescriben:
 * "privado" pasa a rangos/dominios fijos y cualquier otra regla geo se quita entera (nunca se
 * amplía una regla a todo el tráfico).
 */
object LiteGeo {
    private val privateIps = listOf(
        "0.0.0.0/8", "10.0.0.0/8", "100.64.0.0/10", "127.0.0.0/8", "169.254.0.0/16", "172.16.0.0/12",
        "192.0.0.0/24", "192.168.0.0/16", "198.18.0.0/15", "224.0.0.0/4", "240.0.0.0/4",
        "255.255.255.255/32", "::1/128", "fc00::/7", "fe80::/10", "ff00::/8",
    )
    private val privateDomains = listOf(
        "full:localhost", "domain:local", "domain:lan", "domain:localdomain", "domain:home.arpa",
        "domain:internal", "domain:in-addr.arpa", "domain:ip6.arpa",
    )

    private fun isPrivateIp(v: String) = v == "geoip:private" || v.endsWith(":private") && v.startsWith("ext:")
    private fun isGeo(v: String) = v.startsWith("geoip:") || v.startsWith("geosite:") || v.startsWith("ext:") || v.startsWith("ext-")

    /** Devuelve la lista sin entradas geo (con "privado" expandido), o null si no cambió. */
    private fun rewrite(list: JsonArray, ip: Boolean): JsonArray? {
        if (list.none { it.isJsonPrimitive && isGeo(it.asString) }) return null
        val out = JsonArray()
        val seen = HashSet<String>()
        for (e in list) {
            val v = if (e.isJsonPrimitive) e.asString else { out.add(e); continue }
            val add: List<String> = when {
                ip && isPrivateIp(v) -> privateIps
                !ip && v == "geosite:private" -> privateDomains
                isGeo(v) -> emptyList()
                else -> listOf(v)
            }
            add.forEach { if (seen.add(it)) out.add(it) }
        }
        return out
    }

    fun strip(config: String): String = try {
        val root = JsonParser.parseString(config).asJsonObject
        root.getAsJsonObject("routing")?.getAsJsonArray("rules")?.let { rules ->
            val keep = JsonArray()
            for (r in rules) {
                val rule = r.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                var drop = false
                for ((key, isIp) in listOf("domain" to false, "ip" to true, "source" to true)) {
                    val arr = rule.get(key)?.takeIf { it.isJsonArray }?.asJsonArray ?: continue
                    val nw = rewrite(arr, isIp) ?: continue
                    if (nw.size() == 0) drop = true else rule.add(key, nw)
                }
                if (!drop) keep.add(rule)
            }
            root.getAsJsonObject("routing").add("rules", keep)
        }
        root.getAsJsonObject("dns")?.let { dns ->
            dns.get("servers")?.takeIf { it.isJsonArray }?.asJsonArray?.let { servers ->
                val keep = JsonArray()
                for (s in servers) {
                    if (s.isJsonObject) {
                        val o = s.asJsonObject
                        val d0 = o.get("domains")?.takeIf { it.isJsonArray }?.asJsonArray
                        if (d0 != null) {
                            val nw = rewrite(d0, false)
                            if (nw != null) {
                                if (nw.size() == 0) continue // servidor solo para dominios geo: se quita
                                o.add("domains", nw)
                            }
                        }
                        for (k in listOf("expectIPs", "expectedIPs", "unexpectedIPs")) {
                            val a = o.get(k)?.takeIf { it.isJsonArray }?.asJsonArray ?: continue
                            val nw = rewrite(a, true) ?: continue
                            if (nw.size() == 0) o.remove(k) else o.add(k, nw)
                        }
                    }
                    keep.add(s)
                }
                dns.add("servers", keep)
            }
            dns.get("hosts")?.takeIf { it.isJsonObject }?.asJsonObject?.let { hosts ->
                hosts.keySet().filter { isGeo(it) }.forEach { hosts.remove(it) }
            }
        }
        JsonUtil.toJsonPretty(root) ?: config
    } catch (e: Exception) {
        config
    }
}
