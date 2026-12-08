package app.mybooks.ui

import androidx.compose.runtime.Stable
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.libby.LibbyClient
import app.mybooks.sources.libby.LibbyHold
import app.mybooks.sources.libby.LibbyLendingAction
import app.mybooks.sources.libby.LibbyLendingDenial
import app.mybooks.sources.libby.LibbyLendingOption
import app.mybooks.sources.libby.LibbyLendingRejection
import app.mybooks.sources.libby.LibbyLoan
import app.mybooks.sources.libby.LibbySyncSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** One title at one library while the listener acts on it from a source row. */
internal sealed interface LibbyLendingStep {
    data object Idle : LibbyLendingStep
    data object Checking : LibbyLendingStep
    data class ChooseCard(val options: List<LibbyLendingOption>) : LibbyLendingStep
    data class Placing(val action: LibbyLendingAction) : LibbyLendingStep
    data class Placed(val action: LibbyLendingAction, val cardId: String, val cardLabel: String) : LibbyLendingStep
    data class Blocked(val reason: String, val connect: Boolean) : LibbyLendingStep
    data class Rejected(val message: String) : LibbyLendingStep
}

internal fun libbyLendingDenialReason(denial: LibbyLendingDenial): String = when (denial) {
    LibbyLendingDenial.ALREADY_BORROWED -> "Already borrowed on this card"
    LibbyLendingDenial.ON_HOLD -> "On hold on this card"
    LibbyLendingDenial.CARD_EXPIRED -> "This card has expired"
    LibbyLendingDenial.CARD_SUSPENDED -> "This card is suspended"
    LibbyLendingDenial.UNKNOWN_AVAILABILITY -> "Libby could not check availability"
    LibbyLendingDenial.LUCKY_DAY -> "Lucky Day copies are borrowed in Libby only"
    LibbyLendingDenial.NO_COPIES -> "No copies at this library"
    LibbyLendingDenial.LOAN_LIMIT -> "Loan limit reached on this card"
    LibbyLendingDenial.NOT_AVAILABLE -> "Not available on this card"
    LibbyLendingDenial.NO_LENDING_PERIOD -> "Libby did not offer a lending period"
    LibbyLendingDenial.HOLDS_NOT_ALLOWED -> "This card cannot place holds"
    LibbyLendingDenial.HOLD_LIMIT -> "Hold limit reached on this card"
    LibbyLendingDenial.NOT_HOLDABLE -> "This title cannot be held at this library"
}

/** Only the HTTP status and OverDrive's reason code are shown; provider prose never reaches the listener. */
internal fun libbyLendingRejectionMessage(rejection: LibbyLendingRejection): String {
    val action = if (rejection.action == LibbyLendingAction.BORROW) "loan" else "hold"
    val detail = listOfNotNull(rejection.status?.toString(), rejection.result?.takeIf { it.matches(Regex("[A-Za-z][A-Za-z0-9_]{0,79}")) }).joinToString(" ")
    return if (detail.isBlank()) "Libby could not confirm the $action. Try again or open the title in Libby."
    else "Libby rejected the $action ($detail). Open the title in Libby instead."
}

/**
 * The one lending state machine shared by the book-detail rows and the management page. Options are resolved on tap
 * only: OverDrive rate-limits availability lookups, so nothing here runs while a row renders.
 */
@Stable
internal class LibbyLending(
    private val client: LibbyClient,
    private val scope: CoroutineScope,
    private val onBorrowed: (LibbyLendingOption, LibbyLoan) -> Unit,
    private val onSynced: (LibbySyncSnapshot) -> Unit = {},
) {
    private val _steps = MutableStateFlow<Map<String, LibbyLendingStep>>(emptyMap())
    val steps: StateFlow<Map<String, LibbyLendingStep>> get() = _steps
    private var job: Job? = null
    val busy: Boolean get() = job?.isActive == true

    fun key(libraryKey: String, titleId: String) = "$libraryKey:$titleId"
    fun step(libraryKey: String, titleId: String): LibbyLendingStep = _steps.value[key(libraryKey, titleId)] ?: LibbyLendingStep.Idle
    private fun set(libraryKey: String, titleId: String, step: LibbyLendingStep) { _steps.value = _steps.value + (key(libraryKey, titleId) to step) }
    fun clear(libraryKey: String, titleId: String) { _steps.value = _steps.value - key(libraryKey, titleId) }

    /** Tap on Place hold or Borrow: resolve the card's options, then submit, ask which card, or explain why not. */
    fun start(libraryKey: String, titleId: String, libraryName: String?, requestedAction: LibbyLendingAction? = null) {
        if (busy) return
        set(libraryKey, titleId, LibbyLendingStep.Checking)
        job = scope.launch {
            try {
                val options = client.lendingOptions(libraryKey, titleId)
                val eligible = options.filter { it.action != LibbyLendingAction.OFFICIAL && (requestedAction == null || it.action == requestedAction) }
                when {
                    options.isEmpty() -> set(libraryKey, titleId, LibbyLendingStep.Blocked("No connected card for ${libraryName ?: "this library"}", connect = true))
                    eligible.isEmpty() -> set(libraryKey, titleId, LibbyLendingStep.Blocked(
                        options.firstNotNullOfOrNull { it.denial }?.let(::libbyLendingDenialReason) ?: "Libby needs to check this card in the app first.", connect = false))
                    else -> set(libraryKey, titleId, LibbyLendingStep.ChooseCard(eligible))
                }
            } catch (e: CancellationException) { throw e }
            catch (_: IllegalStateException) { set(libraryKey, titleId, LibbyLendingStep.Rejected(UNREACHABLE)) }
            catch (_: Exception) { set(libraryKey, titleId, LibbyLendingStep.Rejected(UNREACHABLE)) }
        }
    }

    fun submit(option: LibbyLendingOption) {
        if (busy) return
        job = scope.launch { performSubmit(option) }
    }

    private suspend fun performSubmit(option: LibbyLendingOption) {
        set(option.libraryKey, option.titleId, LibbyLendingStep.Placing(option.action))
            try {
                check(!option.confirmedTitle.isNullOrBlank() && !option.confirmedLibrary.isNullOrBlank()) { "Libby could not verify this title." }
                client.submitLending(option)
                val snapshot = client.sync()
                onSynced(snapshot)
                if (option.action == LibbyLendingAction.HOLD) {
                    val confirmed = snapshot.holds.any { it.cardId == option.cardId && it.titleId == option.titleId && libbyLibraryMatches(option.libraryKey, it.libraryKey, it.libraryKeys) }
                    set(option.libraryKey, option.titleId, if (confirmed) LibbyLendingStep.Placed(option.action, option.cardId, option.cardLabel)
                        else LibbyLendingStep.Rejected("The hold is not confirmed yet. Refresh your loans or check Libby before trying again."))
                } else {
                    val loan = snapshot.loans.singleOrNull { it.cardId == option.cardId && it.id == option.titleId && libbyLibraryMatches(option.libraryKey, it.libraryKey, it.libraryKeys) }
                    if (loan == null) set(option.libraryKey, option.titleId, LibbyLendingStep.Rejected("The loan is not confirmed yet. Refresh your loans or check Libby before borrowing again."))
                    else {
                        set(option.libraryKey, option.titleId, LibbyLendingStep.Placed(option.action, option.cardId, option.cardLabel))
                        onBorrowed(option, loan)
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: LibbyLendingRejection) { set(option.libraryKey, option.titleId, LibbyLendingStep.Rejected(libbyLendingRejectionMessage(e))) }
            catch (_: IllegalStateException) { set(option.libraryKey, option.titleId, LibbyLendingStep.Rejected(UNCONFIRMED)) }
            catch (_: IllegalArgumentException) { set(option.libraryKey, option.titleId, LibbyLendingStep.Rejected(UNCONFIRMED)) }
            catch (_: Exception) { set(option.libraryKey, option.titleId, LibbyLendingStep.Rejected(UNCONFIRMED)) }
    }

    companion object {
        private const val UNREACHABLE = "Could not reach Libby. Try again or open the title in Libby."
        private const val UNCONFIRMED = "Could not confirm this request. Refresh your loans or check Libby before trying again."
    }
}

/** `LibbyLibraries.mapMedia` suffixes each offer's availability with its library; the catalog model stays untouched. */
internal fun libbyOfferLibraryName(offer: CatalogBook): String? =
    offer.availabilityLabel?.trim()?.takeIf(String::isNotBlank)?.let { label ->
        if (" · " in label) label.substringAfter(" · ").trim().takeIf(String::isNotBlank)
        else label.takeIf { libbyOfferAvailability(offer) == null }
    }

/** Only the catalog's explicit availability states authorize an in-app lending action. */
internal fun libbyOfferAvailability(offer: CatalogBook): String? =
    when (offer.availabilityLabel?.substringBefore(" · ")?.trim()?.lowercase(java.util.Locale.ROOT)) {
        "available to borrow now", "available now" -> "Available now"
        "not available now: place a hold", "not available" -> "Not available"
        else -> null
    }

/** Whole days left on a loan, rounding up; a loan due today reports 0. */
internal fun libbyLoanDaysLeft(dueAtEpochMs: Long?, nowEpochMs: Long = System.currentTimeMillis()): Int? {
    val due = dueAtEpochMs?.takeIf { it > 0 } ?: return null
    return (((due - nowEpochMs).coerceAtLeast(0L) + 86_399_999L) / 86_400_000L).toInt()
}

/** Row status in priority order: confirmed loan, confirmed hold, then the catalog's availability. */
internal fun libbyRowStatus(offer: CatalogBook, loans: List<LibbyLoan>, hold: LibbyHold?, nowEpochMs: Long = System.currentTimeMillis()): String? = when {
    loans.isNotEmpty() -> libbyLoanDaysLeft(loans.firstNotNullOfOrNull { it.dueAtEpochMs }, nowEpochMs)
        ?.let { "In your loans · $it day${if (it == 1) "" else "s"} left" } ?: "In your loans"
    hold != null -> hold.holdListPosition?.takeIf { it > 0 }?.let { "On hold · You’re #$it in line" } ?: "On hold"
    else -> libbyOfferAvailability(offer)
}

/** Aliases come only from the same synced card record, never names or other cards. */
internal fun libbyLibraryMatches(requested: String, canonical: String?, aliases: Set<String>): Boolean =
    requested == canonical || (canonical != null && canonical in aliases && requested in aliases)

/** Catalog queue data is usable only for its original source/library/title and unavailable offers. */
internal fun libbyQueueSummary(offer: CatalogBook): String? {
    if (offer.sourceId != "no.deichman.libby" || libbyOfferAvailability(offer) != "Not available") return null
    val facts = offer.libbyAvailability ?: return null
    if (offer.id != "${facts.libraryKey}:${facts.titleId}") return null
    val waiting = facts.holdsCount?.takeIf { it >= 0 }?.let { "$it waiting" }
    val wait = facts.estimatedWaitDays?.takeIf { it > 0 }?.let { days ->
        if (days < 7 || days % 7 != 0) "About $days day${if (days == 1) "" else "s"}"
        else {
            val weeks = days / 7
            "About $weeks week${if (weeks == 1) "" else "s"}"
        }
    }
    return listOfNotNull(waiting, wait).joinToString(" · ").takeIf { it.isNotEmpty() }
}
