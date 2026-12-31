package com.ecosystem.continuity.pc

/** Ключ і адреси інших пристроїв із PEER_INFO. */
internal class PeerInfo(val secret: String, val ips: List<String>) {
    companion object {
        /** «ключ|адреса1,адреса2». Щойно доданому пристрою ПК шле «ключ|» без адрес, це теж правильно. */
        fun parse(text: String): PeerInfo? {
            val p = text.split('|')
            if (p.size < 2 || p[0].length !in 16..128) return null
            return PeerInfo(p[0], p[1].split(',').filter { it.isNotBlank() })
        }
    }
}

/**
 * Пускає канали лише з чинним ключем. Ключ читається і змінюється під одним замком із переліком каналів,
 * тому рукостискання, почате зі старим ключем, після зміни канал уже не додасть.
 */
internal class PeerGate<C : Any>(private val close: (C) -> Unit) {
    /** Ключ і покоління, у якому його прочитано. */
    class Ticket<K>(val key: K, internal val epoch: Int)

    private var epoch = 0
    private val open = LinkedHashSet<C>()

    /** Перед рукостисканням: бере чинний ключ. null, якщо ключа немає. */
    @Synchronized fun <K : Any> begin(readKey: () -> K?): Ticket<K>? = readKey()?.let { Ticket(it, epoch) }

    /** Після рукостискання: додає канал або закриває його, якщо ключ за цей час змінився. */
    @Synchronized fun admit(ticket: Ticket<*>, channel: C): Boolean {
        if (ticket.epoch != epoch) { close(channel); return false }
        open.add(channel)
        return true
    }

    @Synchronized fun remove(channel: C) { open.remove(channel) }

    @Synchronized fun channels(): List<C> = open.toList()

    /** @param change змінює ключ і каже, чи він справді став іншим; тоді всі відкриті канали закриваються */
    @Synchronized fun update(change: () -> Boolean) {
        if (!change()) return
        epoch++
        open.forEach(close)
        open.clear()
    }
}
