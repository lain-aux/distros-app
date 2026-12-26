package dev.auroxion.distros.data

/**
 * What this phone's kernel can actually do, read from the kernel rather than
 * assumed from a version number.
 *
 * Droidspaces' own `check` reports the same three as optional features, and the
 * kernel is shared by every container, so a container setting cannot add any of
 * them:
 *  - CONFIG_USER_NS: without it bwrap cannot make a user namespace at all, so
 *    glycin's image loader and WebKit's web process cannot be sandboxed, and a
 *    desktop that expects them aborts.
 *  - CONFIG_MACVLAN: without it Droidspaces' macvlan network mode cannot work.
 *  - IPv6 NAT: without it the nat network mode is IPv4 only.
 */
data class KernelFacts(
    /** False when the kernel has no user namespaces. Null when it could not be read. */
    val userNamespaces: Boolean?,
    val macvlan: Boolean?,
    val ipv6Nat: Boolean?,
    /** The running kernel's release string, for the log only. Nothing compares it. */
    val release: String = "",
) {
    /** One line, only for what is missing, so a kernel build has a target list. */
    val missing: String
        get() = buildList {
            if (userNamespaces == false) add("CONFIG_USER_NS")
            if (macvlan == false) add("CONFIG_MACVLAN")
            if (ipv6Nat == false) add("IPv6 NAT")
        }.joinToString(", ")

    val sentence: String
        get() = when {
            missing.isEmpty() -> ""
            else -> "This phone's kernel is missing $missing."
        }
}

object Kernel {
    suspend fun facts(): KernelFacts {
        // The file exists only when the kernel was built with user namespaces, and a 0
        // in it means they are switched off system-wide. Either way bwrap cannot make
        // one, which is what the glycin loader needs.
        // Three answers, not two: absent, present and positive, or unreadable. A read
        // that fails must not be reported as "the kernel lacks it", which is what an
        // empty string used to mean.
        val rawOut = Shell.su(
            "if [ -f /proc/sys/user/max_user_namespaces ]; then cat /proc/sys/user/max_user_namespaces; " +
                "else echo __NOFILE__; fi",
        ).output
        val raw = rawOut.lines().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        val userNs = when {
            raw == "__NOFILE__" -> false
            raw.toLongOrNull() != null -> raw.toLong() > 0
            else -> null
        }
        val mac = Shell.su(
            "grep -c macvlan_link_ops /proc/kallsyms 2>/dev/null; ls -d /sys/module/macvlan 2>/dev/null",
        ).output
        val macvlan = when {
            mac.contains("/sys/module/macvlan") -> true
            mac.lines().firstOrNull()?.trim()?.toIntOrNull()?.let { it > 0 } == true -> true
            mac.isBlank() -> null
            else -> false
        }
        val ip6 = Shell.su(
            "grep -qx nat /proc/net/ip6_tables_names 2>/dev/null && echo yes || echo no",
        ).output.contains("yes")
        val release = Shell.su("uname -r").output.lines()
            .map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        return KernelFacts(userNs, macvlan, ip6, release)
    }
}
