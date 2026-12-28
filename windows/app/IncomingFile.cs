using System;
using System.IO;
using System.Linq;

namespace ContinuityBridge
{
    /// <summary>Файл, що надходить: пишеться в тимчасовий і перейменовується, коли отримано повністю.</summary>
    public class IncomingFile : IDisposable
    {
        private static readonly string[] Reserved = { "CON", "PRN", "AUX", "NUL" };

        private readonly string folder;
        private readonly long size;
        private readonly string temporary;
        private FileStream output;
        private long received;

        public string Name { get; private set; }
        public int Percent { get { return size > 0 ? (int)(received * 100 / size) : 0; } }

        /// <param name="folder">Куди зберегти файл.</param>
        /// <param name="name">Назва від телефону, їй не можна довіряти.</param>
        /// <param name="size">Розмір або -1, якщо телефон його не знає.</param>
        public IncomingFile(string folder, string name, long size)
        {
            this.folder = folder;
            this.size = size;
            Name = SafeName(name);
            Directory.CreateDirectory(folder);
            temporary = Path.Combine(folder, Guid.NewGuid().ToString("N") + ".part");
            output = new FileStream(temporary, FileMode.CreateNew, FileAccess.Write, FileShare.None);
        }

        public void Write(byte[] data)
        {
            received += data.Length;
            if (size >= 0 && received > size) throw new InvalidDataException("File is larger than declared");
            output.Write(data, 0, data.Length);
        }

        public string Finish()
        {
            if (size >= 0 && received != size) throw new InvalidDataException("File is incomplete");
            output.Dispose();
            string target = FreePath();
            File.Move(temporary, target);
            output = null;
            return target;
        }

        /// <summary>Прибирає тимчасовий файл, якщо отримання не завершилося.</summary>
        public void Dispose()
        {
            if (output == null) return;
            try { output.Dispose(); } catch (IOException) { }
            output = null;
            try { File.Delete(temporary); } catch (IOException) { }
        }

        private string FreePath()
        {
            string path = Path.Combine(folder, Name);
            for (int i = 1; File.Exists(path) || Directory.Exists(path); i++)
                path = Path.Combine(folder,
                    Path.GetFileNameWithoutExtension(Name) + " (" + i + ")" + Path.GetExtension(Name));
            return path;
        }

        /// <summary>Лишає тільки назву файлу, без шляху та заборонених символів.</summary>
        public static string SafeName(string name)
        {
            string last = (name ?? "").Split('/', '\\').Last();
            char[] invalid = Path.GetInvalidFileNameChars();
            string safe = new string(last.Select(c => invalid.Contains(c) ? '_' : c).ToArray()).Trim(' ', '.');
            if (safe.Length > 150)
            {
                string extension = Path.GetExtension(safe);
                if (extension.Length > 20) extension = "";
                safe = safe.Substring(0, 150 - extension.Length) + extension;
            }
            if (safe.Length == 0) return "file";
            string stem = safe.Split('.')[0].TrimEnd().ToUpperInvariant();
            bool port = stem.Length == 4 && (stem.StartsWith("COM") || stem.StartsWith("LPT"));
            return port || Reserved.Contains(stem) ? "_" + safe : safe;
        }
    }
}
