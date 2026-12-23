package com.motorota.nav

import org.junit.Assert.*
import org.junit.Test

class RiskWatchTest {
    @Test fun sireneTocaAoEntrarESemRepetirACadaBorda() {
        val w = RiskWatch()
        assertFalse(w.update(false, 1_000)); assertFalse(w.inside)
        assertTrue(w.update(true, 2_000)); assertTrue(w.inside)
        assertFalse(w.update(true, 3_000))
        assertFalse(w.update(false, 10_000)); assertTrue(w.inside) // beirada: continua marcado
        assertFalse(w.update(false, 19_000)); assertFalse(w.inside)
        assertFalse(w.update(true, 60_000)); assertTrue(w.inside) // voltou logo: mostra, sem sirene
        w.update(false, 100_000)
        assertTrue(w.update(true, 300_000)) // bem depois: toca de novo
        assertTrue(w.update(true, 900_000)) // 10 min sem GPS e reaparece dentro da área: toca
        w.reset(); assertFalse(w.inside)
        assertTrue(w.update(true, 901_000)) // viagem nova: toca
    }
}
