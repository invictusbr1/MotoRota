package com.motorota.nav

/**
 * Diz se a moto está em área de risco sem piscar: entra na hora, só sai depois de 15 s fora
 * (a rodovia costura a borda das áreas). A sirene toca ao entrar e, no máximo, uma vez a cada 4 min.
 */
class RiskWatch {
    var inside = false; private set
    private var lastInMs = 0L
    private var lastSirenMs: Long? = null

    /** fim da viagem: a próxima começa do zero */
    fun reset() { inside = false; lastSirenMs = null }

    /** devolve true quando é hora de tocar a sirene */
    fun update(risky: Boolean, nowMs: Long): Boolean {
        val entered = risky && (!inside || nowMs - lastInMs > 15_000) // sem GPS por um tempo também conta como ter saído
        if (risky) { inside = true; lastInMs = nowMs } else if (nowMs - lastInMs > 15_000) inside = false
        if (!entered || lastSirenMs?.let { nowMs - it < 240_000 } == true) return false
        lastSirenMs = nowMs
        return true
    }
}
