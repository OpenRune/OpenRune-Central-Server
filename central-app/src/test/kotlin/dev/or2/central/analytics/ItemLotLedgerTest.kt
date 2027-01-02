package dev.or2.central.analytics

import kotlin.test.Test
import kotlin.test.assertEquals

class ItemLotLedgerTest {
    @Test
    fun `bank merge keeps fifo lots and withdraw splits them`() {
        val ledger = ItemLotLedger()
        ledger.create("inv:1:inv.inv", 995, 100)
        ledger.create("inv:1:inv.inv", 995, 50)
        ledger.move("inv:1:inv.inv", "inv:1:inv.bank", 995, 150, "BANK_DEPOSIT")
        val withdrawn = ledger.move("inv:1:inv.bank", "inv:1:inv.inv", 995, 120, "BANK_WITHDRAWAL")
        assertEquals(2, withdrawn.size)
        assertEquals(100, withdrawn[0].quantity)
        assertEquals(20, withdrawn[1].quantity)
        assertEquals(30, ledger.holdingsOf("inv:1:inv.bank", 995).single().quantity)
    }

    @Test
    fun `noting keeps the same lot id`() {
        val ledger = ItemLotLedger()
        val created = ledger.create("inv:1:inv.inv", 1511, 10)
        val noted = ledger.transform("inv:1:inv.inv", "inv:1:inv.inv", 1511, 1512, 10)
        assertEquals(created.single().lotId, noted.single().lotId)
        assertEquals(10, ledger.holdingsOf("inv:1:inv.inv", 1512).single().quantity)
    }
}
