package dev.auroxion.distros.data

/**
 * Why a container ends up sharing Android's own network.
 *
 * The network mode is a per-container setting, `net_mode=`, one of nat, gateway,
 * macvlan, host, none: read in src/config/load.c (an unknown value falls back to
 * nat), written in src/config/save.c. Droidspaces' own app exposes the same five
 * modes in Android/.../NetworkModePage.kt.
 *
 * NAT is only wired when the container has a network namespace of its own. The host
 * side of that wiring refuses the host's namespace outright: src/net/netns.c,
 * "is the host's own network namespace - refusing to use it". That code is the same
 * in v7.5.0 and v7.6.0; the only change there is RPS receive steering added in
 * 7.6.0. What 7.6.0 does add is ds_unprivileged_fallbacks() in
 * src/container/start.c, which rewrites host to nat for an unprivileged container
 * with a warning; v7.5.0's start.c has no such function.
 */
data class NetReport(
    /** What the container's own config says, or "not set". */
    val mode: String,
    /** True when the container is in Android's own namespace. Null if it could not be compared. */
    val sharesHost: Boolean?,
    /** One sentence naming the cause, from the two facts above. */
    val note: String,
)

object Net {
    private fun inode(line: String?): String? =
        line?.let { Regex("\\[net:([0-9]+)\\]").find(it)?.groupValues?.get(1) }

    suspend fun report(name: String): NetReport {
        val config = runCatching { Ds.config(name) }.getOrDefault(emptyMap())
        val mode = config["net_mode"] ?: "not set"
        val host = inode(
            Shell.su("readlink /proc/1/ns/net 2>/dev/null").output
                .lines().firstOrNull { it.contains("[net:") },
        )
        val running = Ds.isRunning(name)
        val guest = if (!running) null else inode(
            Shell.su(
                "${Ds.BIN} --name='$name' run 'readlink /proc/1/ns/net 2>/dev/null'",
                20_000,
            ).output.lines().firstOrNull { it.contains("[net:") },
        )
        val shares = if (host != null && guest != null) host == guest else null
        val facts = runCatching { Kernel.facts() }.getOrNull()
        val kernelLine = buildString {
            if (facts?.macvlan == false) {
                append(" macvlan cannot work on this phone: its kernel has no CONFIG_MACVLAN.")
            }
            if (facts?.ipv6Nat == false) {
                append(" NAT here is IPv4 only: the kernel has no IPv6 NAT.")
            }
        }.trim()
        val note = when {
            !running -> "The container is not running, so its namespace cannot be compared with Android's."
            shares == null -> "The namespaces could not be compared: ${if (host == null) "Android's own namespace was unreadable" else "the container's was"}."
            shares && mode == "host" ->
                "The config asks for host networking, which is Android's own namespace, so there is nothing for NAT to wire."
            shares ->
                "The config says $mode, but the container is in Android's own namespace: it was created without one of its own, so NAT had nothing to plug into."
            else ->
                "The container has its own network namespace (mode $mode)."
        } + if (kernelLine.isEmpty()) "" else " " + kernelLine
        Journal.record(
            "network for '$name': mode $mode, " + when (shares) {
                true -> "shares Android's namespace"
                false -> "has its own namespace"
                null -> "namespace unknown"
            },
            0,
            note,
        )
        return NetReport(mode, shares, note)
    }

    /** Writes net_mode=nat into the container's own config, while it is stopped. */
    suspend fun useNat(name: String): String? {
        if (Ds.isRunning(name)) return "Stop the container first: Droidspaces reads this setting when it starts"
        val path = Ds.configPath(name)
        val file = Shell.su("cat '$path' 2>/dev/null")
        if (!file.ok) return "Droidspaces' config for $name could not be read at $path"
        val lines = file.output.lines().toMutableList()
        val index = lines.indexOfFirst { it.trim().startsWith("net_mode=") }
        if (index >= 0) lines[index] = "net_mode=nat" else lines += "net_mode=nat"
        val tmp = "/data/local/tmp/distros-container.config"
        val write = Shell.su(
            "printf '%s\\n' ${lines.joinToString(" ") { "'" + it.replace("'", "'\\''") + "'" }} > '$tmp' && " +
                "cp '$tmp' '$path' && rm -f '$tmp' && echo written",
            30_000,
        )
        if (!write.output.contains("written")) return "The config was not written: ${write.output.take(160)}"
        val back = runCatching { Ds.config(name)["net_mode"] }.getOrNull()
        Journal.record(
            "net_mode set to nat for '$name'",
            if (back == "nat") 0 else 1,
            "Droidspaces' config now reads net_mode=$back",
        )
        return if (back == "nat") null else "The file was written but reads back as $back"
    }
}
