using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using System.Web.Script.Serialization;

namespace ContinuityBridge
{
    public class PairedPhone
    {
        public string id { get; set; }
        public string name { get; set; }
        public string tokenHash { get; set; }
    }

    /// <summary>Довірені телефони та сертифікат цього комп'ютера.</summary>
    public class DeviceStore
    {
        private readonly string devicesFile;
        private readonly string certificateFile;
        private readonly object sync = new object();
        private readonly List<PairedPhone> phones = new List<PairedPhone>();

        public X509Certificate2 Certificate { get; private set; }
        public byte[] CertificateHash { get { return Pairing.Hash(Certificate.RawData); } }

        public DeviceStore(string folder)
        {
            Directory.CreateDirectory(folder);
            devicesFile = Path.Combine(folder, "devices.json");
            certificateFile = Path.Combine(folder, "certificate.bin");
            if (File.Exists(devicesFile))
            {
                try
                {
                    phones = new JavaScriptSerializer().Deserialize<List<PairedPhone>>(
                        File.ReadAllText(devicesFile)) ?? phones;
                }
                catch (ArgumentException) { }
            }
            Certificate = LoadCertificate() ?? CreateCertificate();
        }

        public string[] Names { get { lock (sync) return phones.Select(p => p.name).ToArray(); } }

        /// <summary>Запам'ятовує телефон і повертає його секретний токен. Зберігається лише хеш.</summary>
        public string Add(string id, string name)
        {
            byte[] token = Pairing.Random(32);
            lock (sync)
            {
                phones.RemoveAll(p => p.id == id);
                phones.Add(new PairedPhone
                {
                    id = id, name = name, tokenHash = Convert.ToBase64String(Pairing.Hash(token))
                });
                Save();
            }
            return Convert.ToBase64String(token);
        }

        /// <summary>Повертає телефон, якщо токен правильний, інакше null.</summary>
        public PairedPhone Verify(string id, string token)
        {
            byte[] hash;
            try { hash = Pairing.Hash(Convert.FromBase64String(token ?? "")); }
            catch (FormatException) { return null; }
            lock (sync)
            {
                return phones.FirstOrDefault(p =>
                    p.id == id && Pairing.SameBytes(Convert.FromBase64String(p.tokenHash), hash));
            }
        }

        public void Clear()
        {
            lock (sync) { phones.Clear(); Save(); }
        }

        private void Save()
        {
            string temporary = devicesFile + ".tmp";
            File.WriteAllText(temporary, new JavaScriptSerializer().Serialize(phones), Encoding.UTF8);
            if (File.Exists(devicesFile)) File.Replace(temporary, devicesFile, null);
            else File.Move(temporary, devicesFile);
        }

        private X509Certificate2 LoadCertificate()
        {
            if (!File.Exists(certificateFile)) return null;
            try
            {
                return new X509Certificate2(ProtectedData.Unprotect(
                    File.ReadAllBytes(certificateFile), null, DataProtectionScope.CurrentUser), "");
            }
            catch (CryptographicException) { return null; }
        }

        private X509Certificate2 CreateCertificate()
        {
            using (RSA rsa = new RSACng(2048))
            {
                var request = new CertificateRequest(
                    "CN=Continuity Bridge", rsa, HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1);
                using (var created = request.CreateSelfSigned(
                    DateTimeOffset.UtcNow.AddDays(-1), DateTimeOffset.UtcNow.AddYears(20)))
                {
                    byte[] pfx = created.Export(X509ContentType.Pfx, "");
                    // Закритий ключ може прочитати лише цей користувач Windows
                    File.WriteAllBytes(certificateFile,
                        ProtectedData.Protect(pfx, null, DataProtectionScope.CurrentUser));
                    return new X509Certificate2(pfx, "");
                }
            }
        }
    }
}
