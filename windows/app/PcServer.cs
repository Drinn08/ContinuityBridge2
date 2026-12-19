using System;
using System.Collections.Generic;
using System.Linq;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Threading;

namespace ContinuityBridge
{
    /// <summary>Приймає з'єднання від телефонів.</summary>
    public class PcServer
    {
        public const int DefaultPort = 47821;
        private const int MaxSessions = 16;

        private readonly TcpListener listener;
        private readonly IPAddress address;
        private Discovery discovery;
        private readonly List<PhoneSession> sessions = new List<PhoneSession>();
        private volatile bool stopped;

        public DeviceStore Store { get; private set; }
        public IBridgeHost Host { get; private set; }
        public int Port { get { return ((IPEndPoint)listener.LocalEndpoint).Port; } }

        public PcServer(DeviceStore store, IBridgeHost host, IPAddress address, int port)
        {
            Store = store;
            Host = host;
            this.address = address;
            listener = new TcpListener(address, port);
        }

        public void Start()
        {
            listener.Start();
            new Thread(AcceptLoop) { IsBackground = true, Name = "Accept" }.Start();
            // Без пошуку теж можна: телефон пам'ятає адреси
            try { discovery = new Discovery(this, address, Port); }
            catch (SocketException) { }
        }

        public void Stop()
        {
            stopped = true;
            listener.Stop();
            if (discovery != null) discovery.Stop();
            DisconnectAll();
        }

        public PhoneSession[] ReadySessions
        {
            get { lock (sessions) return sessions.Where(s => s.IsReady).ToArray(); }
        }

        public void DisconnectAll()
        {
            PhoneSession[] all;
            lock (sessions) all = sessions.ToArray();
            foreach (PhoneSession session in all) session.Close();
        }

        private void AcceptLoop()
        {
            while (!stopped)
            {
                TcpClient client;
                try { client = listener.AcceptTcpClient(); }
                catch (SocketException)
                {
                    Thread.Sleep(200);
                    continue;
                }
                catch (InvalidOperationException) { return; }

                var session = new PhoneSession(client, this);
                lock (sessions)
                {
                    if (sessions.Count >= MaxSessions)
                    {
                        client.Close();
                        continue;
                    }
                    sessions.Add(session);
                }
                new Thread(session.Run) { IsBackground = true, Name = "Phone" }.Start();
            }
        }

        internal void SessionReady(PhoneSession session)
        {
            // Телефон перепідключився: старе з'єднання вже не потрібне
            PhoneSession[] old;
            lock (sessions)
                old = sessions.Where(s => s != session && s.IsReady && s.PhoneId == session.PhoneId).ToArray();
            foreach (PhoneSession other in old) other.Close();
            Host.PhonesChanged();
        }

        internal void SessionClosed(PhoneSession session)
        {
            lock (sessions) sessions.Remove(session);
            Host.CallChanged(session, CallState.Ended, "");
            Host.PhonesChanged();
        }

        /// <summary>Адреси, за якими телефон може знайти комп'ютер: домашня мережа та Tailscale.</summary>
        public static List<string> LocalAddresses()
        {
            var result = new List<string>();
            foreach (NetworkInterface network in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (network.OperationalStatus != OperationalStatus.Up ||
                    network.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;
                IPInterfaceProperties properties = network.GetIPProperties();
                bool hasGateway = properties.GatewayAddresses.Any(g =>
                    g.Address.AddressFamily == AddressFamily.InterNetwork && !g.Address.Equals(IPAddress.Any));
                foreach (UnicastIPAddressInformation unicast in properties.UnicastAddresses)
                {
                    if (unicast.Address.AddressFamily != AddressFamily.InterNetwork) continue;
                    byte[] bytes = unicast.Address.GetAddressBytes();
                    bool tailscale = bytes[0] == 100 && bytes[1] >= 64 && bytes[1] < 128;
                    if (hasGateway || tailscale) result.Add(unicast.Address.ToString());
                }
            }
            return result;
        }
    }
}
