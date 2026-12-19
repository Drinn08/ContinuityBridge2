using System;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Security;
using System.Net.Sockets;
using System.Security.Authentication;
using System.Text;
using System.Threading;
using ContinuityBridge;

/// <summary>Перевіряє сервер справжнім з'єднанням на цьому ж комп'ютері, без вікна і без блокування екрана.</summary>
internal static class SelfTest
{
    private class FakeHost : IBridgeHost
    {
        public string Folder, Code, Text, Notification, Call;
        public volatile bool Allowed, Accept = true;
        public int Locks;
        public string Battery, Finished;
        public string DownloadFolder { get { return Folder; } }
        public bool PairingAllowed { get { return Allowed; } }
        public bool ConfirmPairing(string name, string code) { Code = code; return Accept; }
        public void PhonesChanged() { }
        public void ClipboardReceived(string text) { Text = text; }
        public void LockRequested() { Interlocked.Increment(ref Locks); }
        public void TransferChanged(string text, int percent = -1) { if (percent == 100) Finished = text; }
        public void NotificationReceived(string title, string text) { Notification = title + "|" + text; }
        public void BatteryChanged(PhoneSession phone, int percent, bool charging) { Battery = percent + "|" + charging; }
        public void CallChanged(PhoneSession phone, string state, string caller) { Call = state + "|" + caller; }
    }

    private static PcServer server;
    private static FakeHost host;

    private static FrameChannel Connect()
    {
        var client = new TcpClient("127.0.0.1", server.Port) { ReceiveTimeout = 10000 };
        var tls = new SslStream(client.GetStream(), false, (s, certificate, chain, errors) =>
            Pairing.SameBytes(Pairing.Hash(certificate.GetRawCertData()), server.Store.CertificateHash));
        tls.AuthenticateAsClient("pc", null, SslProtocols.Tls12, false);
        return new FrameChannel(tls) { ReadLimit = FrameChannel.MaxFrame };
    }

    /// <summary>Шукає комп'ютер так, як це робить телефон. null, якщо відповіді немає.</summary>
    private static Message Find(string certificateHash)
    {
        using (var udp = new UdpClient(new IPEndPoint(IPAddress.Loopback, 0)))
        {
            udp.Client.ReceiveTimeout = 700;
            byte[] request = FrameChannel.Encode(new Message(MessageType.Discover) { text = certificateHash });
            udp.Send(request, request.Length, new IPEndPoint(IPAddress.Loopback, server.Port));
            var from = new IPEndPoint(IPAddress.Any, 0);
            try
            {
                byte[] answer = udp.Receive(ref from);
                return FrameChannel.Decode(answer, 0, answer.Length);
            }
            catch (SocketException) { return null; }
        }
    }

    private static void Check(bool condition, string what)
    {
        Console.WriteLine((condition ? "OK    " : "FAIL  ") + what);
        if (!condition) Environment.ExitCode = 1;
    }

    private static bool WaitFor(Func<bool> condition)
    {
        for (int i = 0; i < 100 && !condition(); i++) Thread.Sleep(50);
        return condition();
    }

    private static bool Closed(FrameChannel channel)
    {
        try { channel.Read(); return false; }
        catch (IOException) { return true; }
    }

    private static FrameChannel StartPair(byte[] commitment, byte[] nonce, out byte[] pcNonce)
    {
        FrameChannel channel = Connect();
        channel.Write(new Message(MessageType.PairStart)
            { deviceId = "phone", name = "Тест", text = Convert.ToBase64String(commitment) });
        Message answer = channel.Read().Message;
        pcNonce = answer.type == MessageType.PairNonce ? Convert.FromBase64String(answer.text) : null;
        if (pcNonce != null)
            channel.Write(new Message(MessageType.PairReveal) { text = Convert.ToBase64String(nonce) });
        return channel;
    }

    private static Message Upload(FrameChannel channel, int id, string name, byte[] data, long size)
    {
        channel.Write(new Message(MessageType.FileStart) { fileId = id, name = name, size = size });
        for (int offset = 0; offset < data.Length; offset += FrameChannel.ChunkSize)
        {
            byte[] part = data.Skip(offset).Take(FrameChannel.ChunkSize).ToArray();
            channel.WriteChunk(id, part, part.Length);
        }
        channel.Write(new Message(MessageType.FileEnd) { fileId = id });
        return channel.Read().Message;
    }

    private static void Main()
    {
        Console.OutputEncoding = Encoding.UTF8;
        string root = Path.Combine(Path.GetTempPath(), "continuity-test-" + Guid.NewGuid().ToString("N"));
        try { Run(root); }
        finally { if (Directory.Exists(root)) Directory.Delete(root, true); }
    }

    private static void Run(string root)
    {
        host = new FakeHost { Folder = Path.Combine(root, "files") };
        string settings = Path.Combine(root, "settings");
        server = new PcServer(new DeviceStore(settings), host, IPAddress.Loopback, 0);
        server.Start();

        // Той самий приклад перевіряє PcProtocolTest у застосунку для Android
        byte[] ones = Enumerable.Repeat((byte)1, 32).ToArray();
        byte[] twos = Enumerable.Repeat((byte)2, 32).ToArray();
        byte[] threes = Enumerable.Repeat((byte)3, 32).ToArray();
        Check(Pairing.Code(ones, twos, threes) == "989 959", "код збігається з еталоном");

        byte[] nonce = Pairing.Random(32), pcNonce;
        StartPair(Pairing.Hash(nonce), nonce, out pcNonce);
        Check(pcNonce == null, "без дозволу новий телефон відхилено");

        string own = Convert.ToBase64String(server.Store.CertificateHash);
        Message found = Find(own);
        Check(found != null && found.type == MessageType.Found && found.text == own &&
            found.name == Environment.MachineName, "знайомий телефон знаходить комп'ютер у мережі");
        Check(Find("") == null, "без дозволу комп'ютер новим телефонам не показується");
        Check(Find(Convert.ToBase64String(ones)) == null, "на пошук чужого комп'ютера не відповідаємо");
        Check(!Discovery.IsNearby(IPAddress.Parse("8.8.8.8")) && Discovery.IsNearby(IPAddress.Parse("192.168.1.5")) &&
            Discovery.IsNearby(IPAddress.Parse("100.100.1.1")), "запити з інтернету відкинуто");

        host.Allowed = true;
        Check(Find("") != null, "під час додавання новий телефон знаходить комп'ютер");
        Check(Closed(StartPair(Pairing.Hash(ones), nonce, out pcNonce)) && host.Code == null,
            "підмінене число відхилено до показу коду");

        host.Accept = false;
        Check(StartPair(Pairing.Hash(nonce), nonce, out pcNonce).Read().Message.type == MessageType.Denied,
            "відмова на комп'ютері зупиняє додавання");
        host.Accept = true;

        FrameChannel phone = StartPair(Pairing.Hash(nonce), nonce, out pcNonce);
        string expected = Pairing.Code(server.Store.CertificateHash, nonce, pcNonce);
        Check(WaitFor(() => host.Code == expected), "коди на обох сторонах однакові");
        phone.Write(new Message(MessageType.PairConfirm));
        Message paired = phone.Read().Message;
        Check(paired.type == MessageType.Paired && paired.text.Length > 40, "телефон додано");
        host.Allowed = false;

        FrameChannel stranger = Connect();
        stranger.Write(new Message(MessageType.Auth) { deviceId = "phone", text = Convert.ToBase64String(nonce) });
        Check(stranger.Read().Message.type == MessageType.Denied, "неправильний токен відхилено");

        stranger = Connect();
        stranger.Write(new Message(MessageType.Lock));
        Check(Closed(stranger) && host.Locks == 0, "команда без перевірки не виконується");

        stranger = Connect();
        stranger.Write(new Message(MessageType.Auth) { text = new string('x', 20000) });
        Check(Closed(stranger), "великий кадр до перевірки відхилено");

        phone = Connect();
        phone.Write(new Message(MessageType.Auth) { deviceId = "phone", text = paired.text });
        Check(phone.Read().Message.type == MessageType.Ready, "відомий телефон підключається сам");
        Check(WaitFor(() => server.ReadySessions.Length == 1), "старе з'єднання замінено новим");

        phone.Write(new Message(MessageType.Clipboard) { text = "Привіт, ПК! їєґ 😀" });
        Check(WaitFor(() => host.Text == "Привіт, ПК! їєґ 😀"), "буфер обміну з телефону");
        phone.Write(new Message(MessageType.Lock));
        Check(WaitFor(() => host.Locks == 1), "команда блокування");

        phone.Write(new Message(MessageType.Notification) { name = "Telegram • Оля", text = "Привіт" });
        Check(WaitFor(() => host.Notification == "Telegram • Оля|Привіт"), "сповіщення з телефону");
        phone.Write(new Message(MessageType.Battery) { size = 87, text = "CHARGING" });
        Check(WaitFor(() => host.Battery == "87|True"), "заряд телефону");
        phone.Write(new Message(MessageType.Call) { name = "Мама", text = CallState.Ringing });
        Check(WaitFor(() => host.Call == "RINGING|Мама"), "вхідний дзвінок");
        server.ReadySessions[0].SendCommand(MessageType.CallAnswer);
        Check(phone.Read().Message.type == MessageType.CallAnswer, "команда відповісти доходить до телефону");

        byte[] data = Pairing.Random(3 * 1024 * 1024 + 123);
        Check(Upload(phone, 1, "фото.jpg", data, data.Length).type == MessageType.FileDone &&
            File.ReadAllBytes(Path.Combine(host.Folder, "фото.jpg")).SequenceEqual(data), "файл з телефону");
        Check(host.Finished == "Отримання: фото.jpg", "видно, скільки файлу вже отримано");
        Upload(phone, 2, "фото.jpg", new byte[0], 0);
        Check(File.Exists(Path.Combine(host.Folder, "фото (1).jpg")), "файл з тією самою назвою не перезаписано");
        Check(Upload(phone, 3, "..\\..\\evil.txt", ones, -1).type == MessageType.FileDone &&
            File.Exists(Path.Combine(host.Folder, "evil.txt")), "шлях у назві файлу ігнорується");
        Check(Upload(phone, 4, "short.bin", ones, 100).type == MessageType.FileFailed, "неповний файл не зберігається");
        Check(Directory.GetFiles(host.Folder, "*.part").Length == 0, "тимчасових файлів не лишилося");
        Check(IncomingFile.SafeName("con.txt") == "_con.txt" && IncomingFile.SafeName("a:b?.txt") == "a_b_.txt" &&
            IncomingFile.SafeName("..") == "file", "небезпечні назви виправлено");

        string source = Path.Combine(root, "звіт.bin");
        File.WriteAllBytes(source, data);
        PhoneSession session = server.ReadySessions[0];
        var sender = new Thread(() => session.SendFile(source));
        sender.Start();
        Message start = phone.Read().Message;
        var received = new MemoryStream();
        Frame frame;
        while ((frame = phone.Read()).Message == null) received.Write(frame.Data, 0, frame.Data.Length);
        sender.Join();
        Check(start.name == "звіт.bin" && start.size == data.Length &&
            frame.Message.type == MessageType.FileEnd && received.ToArray().SequenceEqual(data), "файл на телефон");

        var reopened = new DeviceStore(settings);
        Check(reopened.Verify("phone", paired.text) != null &&
            Pairing.SameBytes(reopened.CertificateHash, server.Store.CertificateHash), "після перезапуску все збережено");
        Check(!File.ReadAllText(Path.Combine(settings, "devices.json")).Contains(paired.text), "токен на диску не зберігається");

        server.Store.Clear();
        server.DisconnectAll();
        Check(WaitFor(() => host.Call == "ENDED|"), "обрив зв'язку ховає вікно дзвінка");
        phone = Connect();
        phone.Write(new Message(MessageType.Auth) { deviceId = "phone", text = paired.text });
        Check(phone.Read().Message.type == MessageType.Denied, "забутий телефон більше не підключиться");
        server.Stop();
    }
}
