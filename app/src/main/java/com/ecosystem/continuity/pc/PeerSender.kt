package com.ecosystem.continuity.pc

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Відправляє з одного окремого потоку, у порядку надходження: сповіщення й заряд приходять
 * у головному потоці, а там Android мережу забороняє.
 */
internal class PeerSender<C>(
    private val channels: () -> List<C>,
    private val write: (C, String) -> Unit,
    private val close: (C) -> Unit,
) {
    // Повільний планшет не має накопичувати пам'ять: зайві найстаріші повідомлення викидаємо
    private val queue = ThreadPoolExecutor(
        1, 1, 30, TimeUnit.SECONDS, LinkedBlockingQueue(MAX_WAITING),
        { Thread(it, "peer-send").apply { isDaemon = true } }, ThreadPoolExecutor.DiscardOldestPolicy()
    ).apply { allowCoreThreadTimeOut(true) }

    /**
     * Канали беремо в мить відправки: закритим після зміни ключа нічого не дістанеться.
     * @param to яким каналам це призначено
     */
    fun send(text: String, to: (C) -> Boolean = { true }) = queue.execute {
        for (channel in channels().filter(to)) {
            // Після невдалої відправки лічильник шифру вже не збігається: закриваємо, планшет підключиться знову
            try { write(channel, text) } catch (_: Exception) { close(channel) }
        }
    }

    /** Тримає канали живими: без пінгів тиха лінія рветься за строком очікування. Займає свій потік. */
    fun pingWhile(periodMs: Long, active: () -> Boolean) {
        while (true) {
            Thread.sleep(periodMs)
            if (!active()) return
            send(PING)
        }
    }

    companion object {
        const val MAX_WAITING = 50

        /** Старі версії невідомий текст пропускають, тож протокол лишається сумісним. */
        const val PING = "PING"
    }
}
