// Приймач звуку планшета для MyIsland (WPF .NET 10). NuGet: NAudio.
// Підключення: в обробнику повідомлень сесії телефону
//   - на повідомлення з Type "AUDIO_START" викликати audio.Start(), "AUDIO_STOP" — audio.Stop();
//   - на чанк з fileId == 0x41554449 викликати audio.Push(data) (не як файл!);
//   - при обриві сесії викликати audio.Stop().
using NAudio.Wave;

public sealed class AudioReceiver : IDisposable
{
    public const int StreamId = 0x41554449;
    private WaveOutEvent? _out;
    private BufferedWaveProvider? _buffer;

    // PCM 16 біт, 48000 Гц, стерео; чанк = 20 мс
    public void Start()
    {
        Stop();
        _buffer = new BufferedWaveProvider(new WaveFormat(48000, 16, 2))
        {
            BufferDuration = TimeSpan.FromMilliseconds(300),
            DiscardOnBufferOverflow = true   // краще пропустити шматок, ніж копити затримку
        };
        _out = new WaveOutEvent { DesiredLatency = 80 };
        _out.Init(_buffer);
        _out.Play();
    }

    public void Push(byte[] data)
    {
        if (_buffer == null) return;
        _buffer.AddSamples(data, 0, data.Length);
    }

    public void Stop()
    {
        _out?.Stop();
        _out?.Dispose();
        _out = null;
        _buffer = null;
    }

    public void Dispose() => Stop();
}
