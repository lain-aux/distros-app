package dev.auroxion.distros.data

import android.util.Base64

/** One account inside the container, as its own /etc/passwd describes it. */
data class DesktopAccount(
    val name: String,
    val uid: Int,
    val home: String,
    val shell: String,
    val ownsFiles: Boolean,
)

/**
 * The accounts a container actually has.
 *
 * Droidspaces' own app lists them the same way: awk over /etc/passwd taking
 * 1000 <= uid < 65534 and skipping the nixbld service accounts
 * (Android/app/src/main/java/com/droidspaces/app/util/ContainerUsersManager.kt in
 * Droidspaces-OSS). This adds the uid and home to each row, because that is what
 * decides whose files the desktop's are, and marks the accounts whose home already
 * holds files, so the default is a real person rather than the first line of a file.
 */
data class DesktopAccounts(
    val accounts: List<DesktopAccount> = emptyList(),
    val error: String? = null,
) {
    val regular: List<DesktopAccount> get() = accounts.filter { it.name != "root" }

    /** The account to start with: one whose home holds files, else the lowest uid. */
    val suggested: String?
        get() = regular.firstOrNull { it.ownsFiles && it.home.isNotBlank() }?.name
            ?: regular.minByOrNull { it.uid }?.name
            ?: accounts.firstOrNull { it.name == "root" }?.name
}

object DesktopAccountProbe {
    /**
     * Read inside the container, as a file, not as a string in a host shell: this
     * script has its own $ and $( ), and the host would expand them.
     */
    private val SCRIPT = """
while IFS=: read -r name _ uid _ _ home shell; do
  case "${'$'}name" in nixbld*) continue ;; esac
  case "${'$'}uid" in ''|*[!0-9]*) continue ;; esac
  if [ "${'$'}uid" -ge 1000 ] && [ "${'$'}uid" -lt 65534 ]; then
    owns=0
    if [ -d "${'$'}home" ] && [ -n "${'$'}(ls -A "${'$'}home" 2>/dev/null)" ]; then owns=1; fi
    printf '%s|%s|%s|%s|%s\n' "${'$'}name" "${'$'}uid" "${'$'}home" "${'$'}shell" "${'$'}owns"
  fi
done < /etc/passwd
if [ -d /root ]; then printf '%s|%s|%s|%s|%s\n' root 0 /root /bin/sh 1; fi
"""

    suspend fun read(container: String): DesktopAccounts {
        val encoded = Base64.encodeToString(SCRIPT.toByteArray(), Base64.NO_WRAP)
        val run = Shell.su(
            "${Ds.BIN} --name='$container' run 'echo $encoded | base64 -d | sh'",
            40_000,
        )
        val lines = run.output.lines().map { it.trim() }
        val rows = lines.filter { it.count { c -> c == '|' } == 4 }
        val accounts = rows.mapNotNull { row ->
            val f = row.split("|")
            val uid = f[1].toIntOrNull() ?: return@mapNotNull null
            DesktopAccount(f[0], uid, f[2], f[3], f[4] == "1")
        }.distinctBy { it.name }
        if (accounts.isEmpty()) {
            val why = lines.firstOrNull { it.isNotEmpty() && it.count { c -> c == '|' } != 4 }
                ?: if (run.output.isBlank()) "the container gave no answer"
                else "no account in this distro has a uid of 1000 or more"
            return DesktopAccounts(error = why.take(240))
        }
        Journal.record(
            "accounts read in '$container'",
            0,
            accounts.joinToString(", ") { "${it.name}(${it.uid})" },
        )
        return DesktopAccounts(
            accounts = accounts.sortedBy { if (it.name == "root") Int.MAX_VALUE else it.uid },
        )
    }
}
