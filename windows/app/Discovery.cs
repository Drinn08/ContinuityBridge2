using System;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Threading;

namespace ContinuityBridge
{
    /// <summary>
    /// Відповідає телефону, який шукає комп'ютер у домашній мережі (UDP, той самий номер порту).
    /// Чужим не відповідає: телефон має знати наш сертифікат або на комп'ютері зараз додають телефон.
    /// </summary>
    public class Discovery
    {
        private const int ConnectionResetOption = -1744830452;

        private readonly PcServer server;
        private readonly UdpClient socket;
        private volatile bool stopped;

        public Discovery(PcServer server, IPAddress address, int port)
        {
            this.server = server;
            socket = new UdpClient(new IPEndPoint(address, port));
            // Інакше зниклий телефон, якому ми відповіли, зупинив би прийом помилкою
            socket.Client.IOControl(ConnectionResetOption, new byte[4], null);
            new Thread(Loop) { IsBackground = true, Name = "Discovery" }.Start();
        }

        public void Stop()
        {
            stopped = true;
            socket.Close();
        }

        private void Loop()
        {
            while (!stopped)
            {
                try
                {
                    var from = new IPEndPoint(IPAddress.Any, 0);
                    byte[] request = socket.Receive(ref from);
                    Message answer = IsNearby(from.Address) ? Answer(request) : null;
                    if (answer == null) continue;
                    byte[] data = FrameChannel.Encode(answer);
                    socket.Send(data, data.Length, from);
                }
                catch (SocketException) { if (!stopped) Thread.Sleep(200); }
                catch (ObjectDisposedException) { return; }
            }
        }

        private Message Answer(byte[] request)
        {
            Message message;
            try { message = FrameChannel.Decode(request, 0, request.Length); }
            catch (InvalidDataException) { return null; }
            if (message.type != MessageType.Discover) return null;

            string own = Convert.ToBase64String(server.Store.CertificateHash);
            bool known = message.text == own;
            bool adding = string.IsNullOrEmpty(message.text) && server.Host.PairingAllowed;
            if (!known && !adding) return null;
            return new Message(MessageType.Found) { name = Environment.MachineName, text = own };
        }

        /// <summary>Лише домашні адреси: з інтернету запит міг прийти з підробленою адресою.</summary>
        public static bool IsNearby(IPAddress address)
        {
            byte[] b = address.GetAddressBytes();
            if (b.Length != 4) return false;
            return b[0] == 10 || b[0] == 127 || (b[0] == 192 && b[1] == 168) || (b[0] == 172 && b[1] >= 16 && b[1] < 32)
                || (b[0] == 169 && b[1] == 254) || (b[0] == 100 && b[1] >= 64 && b[1] < 128);
        }
    }
}
