using System;
using System.Collections.Generic;
using System.IO;
using System.Net;
using System.Security.Cryptography;
using System.Text;

namespace ContinuityBridge
{
    /// <summary>Типи повідомлень. Мають збігатися з PcMessageType у застосунку для Android.</summary>
    public static class MessageType
    {
        public const string PairStart = "PAIR_START";
        public const string PairNonce = "PAIR_NONCE";
        public const string PairReveal = "PAIR_REVEAL";
        public const string PairConfirm = "PAIR_CONFIRM";
        public const string Paired = "PAIRED";
        public const string Auth = "AUTH";
        public const string Ready = "READY";
        public const string Denied = "DENIED";
        public const string Ping = "PING";
        /// <summary>Заряд телефону: size — відсотки, text — CHARGING, якщо заряджається.</summary>
        public const string Battery = "BATTERY";
        public const string Clipboard = "CLIPBOARD";
        public const string Lock = "LOCK";
        public const string Notification = "NOTIFICATION";
        public const string Call = "CALL";
        public const string CallAnswer = "CALL_ANSWER";
        public const string CallReject = "CALL_REJECT";
        public const string CallSilence = "CALL_SILENCE";
        public const string FileStart = "FILE_START";
        public const string FileEnd = "FILE_END";
        public const string FileCancel = "FILE_CANCEL";
        public const string FileDone = "FILE_DONE";
        public const string FileFailed = "FILE_FAILED";
        // Пошук у домашній мережі, окремі пакети UDP. text — хеш сертифіката комп'ютера
        public const string Discover = "DISCOVER";
        public const string Found = "FOUND";
    }

    /// <summary>Стани дзвінка. Мають збігатися з PcCallState у застосунку для Android.</summary>
    public static class CallState
    {
        public const string Ringing = "RINGING";
        public const string Active = "ACTIVE";
        public const string Ended = "ENDED";
    }

    /// <summary>Повідомлення JSON. Назви полів є частиною протоколу.</summary>
    public class Message
    {
        public string type { get; set; }
        public string deviceId { get; set; }
        public string name { get; set; }
        public string text { get; set; }
        public int fileId { get; set; }
        public long size { get; set; }
        public List<string> items { get; set; }

        public Message() : this("") { }

        public Message(string messageType)
        {
            type = messageType;
            deviceId = "";
            name = "";
            text = "";
            items = new List<string>();
        }
    }

    /// <summary>Кадр: або повідомлення, або частина файлу.</summary>
    public class Frame
    {
        public Message Message;
        public int FileId;
        public byte[] Data;
    }

    /// <summary>
    /// Кадри поверх потоку: 4 байти довжини (big-endian), байт виду, вміст.
    /// Читає один потік; записувати можна з кількох.
    /// </summary>
    public class FrameChannel
    {
        public const int MaxFrame = 1024 * 1024;
        public const int MaxHandshakeFrame = 8 * 1024;
        public const int ChunkSize = 64 * 1024;
        private const byte KindMessage = 1;
        private const byte KindChunk = 2;

        private readonly Stream stream;
        private readonly object writeLock = new object();

        /// <summary>До перевірки пристрою приймаються лише малі кадри.</summary>
        public int ReadLimit = MaxHandshakeFrame;

        public FrameChannel(Stream stream) { this.stream = stream; }

        public void Write(Message message)
        {
            byte[] json = Encode(message);
            if (json.Length + 1 > MaxFrame) throw new InvalidDataException("Message is too large");
            WriteFrame(KindMessage, json, json.Length, new byte[0]);
        }

        public void WriteChunk(int fileId, byte[] data, int count)
        {
            WriteFrame(KindChunk, data, count, BitConverter.GetBytes(IPAddress.HostToNetworkOrder(fileId)));
        }

        private void WriteFrame(byte kind, byte[] data, int count, byte[] prefix)
        {
            byte[] frame = new byte[5 + prefix.Length + count];
            BitConverter.GetBytes(IPAddress.HostToNetworkOrder(1 + prefix.Length + count)).CopyTo(frame, 0);
            frame[4] = kind;
            prefix.CopyTo(frame, 5);
            Buffer.BlockCopy(data, 0, frame, 5 + prefix.Length, count);
            lock (writeLock)
            {
                stream.Write(frame, 0, frame.Length);
                stream.Flush();
            }
        }

        public Frame Read()
        {
            int length = IPAddress.NetworkToHostOrder(BitConverter.ToInt32(ReadExactly(4), 0));
            if (length < 1 || length > ReadLimit) throw new InvalidDataException("Bad frame length");
            byte[] body = ReadExactly(length);
            if (body[0] == KindMessage)
                return new Frame { Message = Decode(body, 1, length - 1) };
            if (body[0] == KindChunk && length >= 5)
            {
                byte[] data = new byte[length - 5];
                Buffer.BlockCopy(body, 5, data, 0, data.Length);
                return new Frame
                {
                    FileId = IPAddress.NetworkToHostOrder(BitConverter.ToInt32(body, 1)),
                    Data = data
                };
            }
            throw new InvalidDataException("Unknown frame");
        }

        public static byte[] Encode(Message message) { return Encoding.UTF8.GetBytes(Json.Write(message)); }

        public static Message Decode(byte[] data, int offset, int count)
        {
            try
            {
                var message = Json.Read<Message>(Encoding.UTF8.GetString(data, offset, count));
                if (message != null) return message;
            }
            catch (ArgumentException) { }
            catch (InvalidOperationException) { }
            throw new InvalidDataException("Bad message");
        }

        /// <summary>Читає наступне повідомлення, яке має бути саме такого типу.</summary>
        public Message Expect(string type)
        {
            Frame frame = Read();
            if (frame.Message == null || frame.Message.type != type)
                throw new InvalidDataException("Expected " + type);
            return frame.Message;
        }

        private byte[] ReadExactly(int count)
        {
            byte[] buffer = new byte[count];
            int offset = 0;
            while (offset < count)
            {
                int read = stream.Read(buffer, offset, count - offset);
                if (read == 0) throw new EndOfStreamException();
                offset += read;
            }
            return buffer;
        }
    }

    /// <summary>
    /// Код підтвердження. Телефон спершу надсилає хеш свого випадкового числа, і лише
    /// отримавши число комп'ютера, розкриває своє. Тому той, хто втрутився в з'єднання,
    /// не може підібрати числа так, щоб коди на обох екранах збіглися.
    /// </summary>
    public static class Pairing
    {
        public static byte[] Random(int size)
        {
            byte[] bytes = new byte[size];
            using (var random = RandomNumberGenerator.Create()) random.GetBytes(bytes);
            return bytes;
        }

        public static byte[] Hash(params byte[][] parts)
        {
            using (var sha = SHA256.Create())
            using (var all = new MemoryStream())
            {
                foreach (byte[] part in parts) all.Write(part, 0, part.Length);
                return sha.ComputeHash(all.ToArray());
            }
        }

        public static string Code(byte[] certificateHash, byte[] phoneNonce, byte[] pcNonce)
        {
            byte[] hash = Hash(Encoding.ASCII.GetBytes("continuity-code"), certificateHash, phoneNonce, pcNonce);
            uint number = ((uint)hash[0] << 24) | ((uint)hash[1] << 16) | ((uint)hash[2] << 8) | hash[3];
            string digits = (number % 1000000).ToString("D6");
            return digits.Substring(0, 3) + " " + digits.Substring(3);
        }

        public static bool SameBytes(byte[] a, byte[] b)
        {
            if (a.Length != b.Length) return false;
            int difference = 0;
            for (int i = 0; i < a.Length; i++) difference |= a[i] ^ b[i];
            return difference == 0;
        }
    }
}
