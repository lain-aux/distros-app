import dev.auroxion.distros.data.LookCodec
import dev.auroxion.distros.data.PrimaryAction
import dev.auroxion.distros.data.SessionCard
import dev.auroxion.distros.data.SessionLog
import dev.auroxion.distros.data.ShowNotice
import java.io.File

/**
 * The card rule and the sentence rule, exercised without a phone.
 *
 * This is the acceptance list: it says which of the five cases the rule passes as
 * code. It does not render the UI and it does not touch a container.
 */

var failures = 0

fun check(case: String, condition: Boolean, detail: String) {
    if (condition) {
        println("PASS  $case  $detail")
    } else {
        failures++
        println("FAIL  $case  $detail")
    }
}

fun main() {
    val arch = "Arch"
    val debian = "Debian"

    // Case 1: container running, no guest -> row only, no card.
    val case1 = listOf(SessionCard.Candidate(arch, running = true, guest = false))
    check(
        "case 1",
        SessionCard.active(case1) == null && SessionCard.listed(case1) == listOf(arch),
        "running with no guest: no card, and the row is listed",
    )

    // Case 2: guest connected for that container -> card, Show desktop exists.
    val case2 = listOf(SessionCard.Candidate(arch, running = true, guest = true))
    check(
        "case 2",
        SessionCard.active(case2) == arch && SessionCard.listed(case2).isEmpty(),
        "running with a guest: the card is $arch, and it is not also a row",
    )

    // Case 3: the guest exits while the container stays up -> the card goes, the row returns.
    val case3 = listOf(SessionCard.Candidate(arch, running = true, guest = false))
    check(
        "case 3",
        SessionCard.active(case3) == null && SessionCard.listed(case3) == listOf(arch),
        "guest gone, container up: no card, the row is back",
    )

    // Case 4: a second distro starts while an old session is over. The rule reads
    // the two flags only, so nothing a log still says can revive the old card.
    val case4 = listOf(
        SessionCard.Candidate(arch, running = true, guest = false),
        SessionCard.Candidate(debian, running = true, guest = true),
    )
    check(
        "case 4",
        SessionCard.active(case4) == debian && SessionCard.listed(case4) == listOf(arch),
        "the old distro stays a row, only the live session has the card",
    )

    // A stopped container can never be the card, whatever else is true.
    val stopped = listOf(SessionCard.Candidate(arch, running = false, guest = true))
    check("case 1b", SessionCard.active(stopped) == null, "a stopped container is never the session")

    // Case 5: the sentences. A running distro is never told to start, in any state.
    val runningSentences = ShowNotice.Why.entries.map { why ->
        ShowNotice.noDesktop(arch, running = true, why = why)
    }
    check(
        "case 5",
        runningSentences.none { it.contains("start", ignoreCase = true) } &&
            runningSentences.none { it.contains("is not running") },
        "no sentence for a running $arch says start, or says it is not running",
    )
    check(
        "case 5a",
        ShowNotice.noDesktop(arch, running = false, why = ShowNotice.Why.NoGuest) ==
            "$arch is not running, so there is nothing to bring back.",
        "stopped: says so, and that is the only case that can",
    )
    check(
        "case 5b",
        ShowNotice.noDesktop(arch, running = true, why = ShowNotice.Why.NoGuest) ==
            "$arch is running, but nothing in it is connected to zygone yet, " +
            "so there is no desktop to bring back.",
        "running with no guest: names both facts",
    )
    check(
        "case 5c",
        ShowNotice.why("no desktop is waiting") == ShowNotice.Why.NoGuest &&
            ShowNotice.why("the desktop has no window yet") == ShowNotice.Why.NoWindow &&
            ShowNotice.why("") == ShowNotice.Why.NoGuest,
        "zygone's own answers map to the right reason",
    )

    // The session start in zygone's log survives the app's process.
    val f = File.createTempFile("zygone-session", ".txt")
    SessionLog.attach(f)
    SessionLog.begin("Arch", 12_345L)
    SessionLog.attach(f)
    check(
        "case 5d",
        SessionLog.baseline() == 12_345L && SessionLog.container() == "Arch",
        "the recorded start of the session is still there after a fresh read",
    )
    f.delete()

    // The primary button: one value decides the label and the action.
    fun d(running: Boolean, guest: Boolean, known: Boolean, starting: Boolean = false) =
        PrimaryAction.decide(present = true, running = running, guest = guest, guestKnown = known, starting = starting)

    check(
        "button 1",
        d(running = true, guest = true, known = true).kind == PrimaryAction.Kind.ReturnToDesktop &&
            PrimaryAction.showsDesktop(d(running = true, guest = true, known = true).kind),
        "a live guest: Return to desktop, and that action shows",
    )
    check(
        "button 2",
        d(running = true, guest = false, known = true).kind == PrimaryAction.Kind.ReturnToDesktop &&
            PrimaryAction.showsDesktop(d(running = true, guest = false, known = true).kind),
        "running with no guest: still Return to desktop, and that action only shows",
    )
    check(
        "button 3",
        d(running = false, guest = false, known = true).kind == PrimaryAction.Kind.Launch,
        "stopped: the launch action",
    )
    val unknown = d(running = true, guest = false, known = false)
    check(
        "button 4",
        unknown.kind == PrimaryAction.Kind.Unknown && !unknown.enabled && !PrimaryAction.showsDesktop(unknown.kind),
        "running with an unanswered probe: says it does not know, is disabled, never falls back to launching",
    )
    check(
        "button 5",
        !d(running = true, guest = true, known = true, starting = true).enabled,
        "while starting the button is disabled, whatever the guest says",
    )
    check(
        "button 6",
        PrimaryAction.Kind.entries.none { k ->
            k == PrimaryAction.Kind.ReturnToDesktop && !PrimaryAction.showsDesktop(k)
        },
        "the show label can never carry the launch action",
    )
    check(
        "button 7",
        listOf(true, false).all { running ->
            listOf(true, false).none { guest ->
                d(running = running, guest = guest, known = true).kind == PrimaryAction.Kind.LaunchDesktop
            }
        },
        "no answered probe ever offers a launch from the primary button",
    )

    // A stored look, in every shape a build of this app has written it.
    val oldShape = LookCodec.look("Arch", "archlinux", "primary")
    check(
        "look 1",
        oldShape.first.accentArgb != null && oldShape.second,
        "the older palette name is read as a colour, and marked for migration",
    )
    val newShape = LookCodec.look("Arch", "archlinux", 0xFF00FF00.toInt())
    check(
        "look 2",
        newShape.first.accentArgb == 0xFF00FF00.toInt() && !newShape.second,
        "the picker's colour is read as it was written, with no migration",
    )
    val foreign = LookCodec.look(42, listOf("x"), true)
    check(
        "look 3",
        foreign.first.displayName == null && foreign.first.mark == null && foreign.first.accentArgb == null &&
            foreign.second,
        "a foreign type in every field resolves to the default look, and says it needs rewriting",
    )
    val hex = LookCodec.accent("#3366CC")
    check(
        "look 4",
        hex.argb == 0xFF3366CC.toInt(),
        "a hex string is read, so a half-migrated value still shows a colour",
    )
    check(
        "look 5",
        LookCodec.accent("not a colour").argb == null && LookCodec.accent(null).argb == null,
        "a value that is not a colour resolves to the theme's, never to a throw",
    )

    println(if (failures == 0) "ALL PASS" else "$failures FAILED")
    if (failures != 0) throw IllegalStateException("$failures acceptance checks failed")
}
