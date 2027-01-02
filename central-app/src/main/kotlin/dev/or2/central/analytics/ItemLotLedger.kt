package dev.or2.central.analytics

/**
 * FIFO lot movements for stacked, noted, and banked items. A stack is a list of lots in one
 * container; splits take from the oldest lot first.
 */
class ItemLotLedger {
    data class Holding(val lotId: Long, val container: String, var itemId: Int, var quantity: Int)

    data class Move(
        val lotId: Long,
        val action: String,
        val quantity: Int,
        val itemId: Int,
        val fromContainer: String?,
        val toContainer: String?,
    )

    private var nextLotId = 1L
    private val holdings = ArrayList<Holding>()
    val createdLots = ArrayList<Pair<Long, Int>>()

    fun create(container: String, itemId: Int, quantity: Int): List<Move> {
        if (quantity <= 0) return emptyList()
        val lotId = nextLotId++
        createdLots += lotId to itemId
        holdings += Holding(lotId, container, itemId, quantity)
        return listOf(Move(lotId, "CREATED", quantity, itemId, null, container))
    }

    fun move(from: String, to: String, itemId: Int, quantity: Int, action: String): List<Move> {
        return take(from, itemId, quantity, action, to)
    }

    fun destroy(from: String, itemId: Int, quantity: Int, action: String): List<Move> {
        return take(from, itemId, quantity, action, null)
    }

    fun transform(from: String, to: String, inputItemId: Int, outputItemId: Int, quantity: Int): List<Move> {
        val taken = take(from, inputItemId, quantity, "TRANSFORMED", to)
        for (move in taken) {
            val holding = holdings.first { it.lotId == move.lotId && it.container == to }
            holding.itemId = outputItemId
        }
        return taken.map { it.copy(itemId = outputItemId) }
    }

    fun holdingsOf(container: String, itemId: Int): List<Holding> =
        holdings.filter { it.container == container && it.itemId == itemId && it.quantity > 0 }

    private fun take(
        from: String,
        itemId: Int,
        quantity: Int,
        action: String,
        to: String?,
    ): List<Move> {
        if (quantity <= 0) return emptyList()
        var remaining = quantity
        val moves = ArrayList<Move>()
        val sources = holdings.filter { it.container == from && it.itemId == itemId && it.quantity > 0 }
            .sortedBy { it.lotId }
        for (source in sources) {
            if (remaining <= 0) break
            val qty = minOf(source.quantity, remaining)
            source.quantity -= qty
            remaining -= qty
            if (to != null) {
                val dest = holdings.firstOrNull { it.lotId == source.lotId && it.container == to }
                if (dest == null) {
                    holdings += Holding(source.lotId, to, itemId, qty)
                } else {
                    dest.quantity += qty
                }
            }
            moves += Move(source.lotId, action, qty, itemId, from, to)
        }
        holdings.removeAll { it.quantity <= 0 }
        if (remaining > 0 && to != null) {
            moves += create(to, itemId, remaining).map { it.copy(action = action, fromContainer = from) }
        } else if (remaining > 0) {
            val created = create(from, itemId, remaining)
            moves += destroy(from, itemId, remaining, action)
            createdLots.removeAll { lot -> created.any { it.lotId == lot.first } }
        }
        return moves
    }
}
