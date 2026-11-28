package dev.lelonio.square.thor.display

/** Roles describe content, never a manufacturer, physical position or fixed display ID. */
enum class DisplayRole { PLAYER, BROWSER }

data class DisplaySelection(val id: Int?, val signature: String? = null)

/** Pure policy: stale IDs cannot silently select a different, reconnected display. */
object DisplayRoles {
    fun resolve(
        available: List<ThorDisplayInfo>,
        playerSelection: DisplaySelection = DisplaySelection(null),
        browserSelection: DisplaySelection = DisplaySelection(null),
    ): ThorDisplays {
        val usable = available.filter { it.isOn }.sortedBy { it.id }
        fun selected(selection: DisplaySelection, candidates: List<ThorDisplayInfo>): ThorDisplayInfo? {
            if (selection.signature == null) return candidates.firstOrNull { it.id == selection.id }
            val matches = candidates.filter { it.signature == selection.signature }
            return matches.singleOrNull() ?: matches.firstOrNull { it.id == selection.id }
        }
        val player = selected(playerSelection, usable) ?: usable.firstOrNull { it.id == 0 } ?: usable.firstOrNull()
        val rest = usable.filter { it.id != player?.id }
        val browser = selected(browserSelection, rest) ?: rest.firstOrNull { it.isPresentation } ?: rest.firstOrNull()
        return ThorDisplays(player?.id ?: 0, browser?.id, available)
    }
}
