# Звук планшета на ПК (протокол, v1.33)

Спосіб: захоплення звуку Android (AudioPlaybackCapture) і передача по вже встановленому
захищеному каналу (Wi-Fi або Tailscale). Bluetooth-колонку не обрано: затримка більша, ПК не завжди
сприймає планшет, а зв'язок із ПК уже є.

Повідомлення: `AUDIO_START` (text = `pcm16;48000;2`), далі кадри-чанки з `fileId = 0x41554449`
(сирий PCM 16 біт, стерео, по 20 мс = 3840 байт), `AUDIO_STOP`.

Потрібно на ПК (MyIsland): у обробнику кадрів на `AUDIO_START` створити `WaveOutEvent` + `BufferedWaveProvider`
(NAudio, 48000 Hz, 16 bit, 2 ch, буфер ~100 мс, DiscardOnBufferOverflow = true), на чанк з цим fileId —
`AddSamples`, на `AUDIO_STOP` — зупинити.
