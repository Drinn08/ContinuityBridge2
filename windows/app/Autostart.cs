using System.Windows.Forms;
using Microsoft.Win32;

namespace ContinuityBridge
{
    /// <summary>Запуск разом із Windows для поточного користувача. Прав адміністратора не потребує.</summary>
    public static class Autostart
    {
        /// <summary>З цим параметром програма стартує без вікна, лише зі значком біля годинника.</summary>
        public const string BackgroundArgument = "--background";

        private const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";
        private const string ValueName = "ContinuityBridge";

        private static string Command
        {
            get { return "\"" + Application.ExecutablePath + "\" " + BackgroundArgument; }
        }

        public static bool Enabled
        {
            get
            {
                using (RegistryKey key = Registry.CurrentUser.OpenSubKey(RunKey))
                    return key != null && key.GetValue(ValueName) != null;
            }
            set
            {
                using (RegistryKey key = Registry.CurrentUser.CreateSubKey(RunKey))
                {
                    if (value) key.SetValue(ValueName, Command);
                    else key.DeleteValue(ValueName, false);
                }
            }
        }

        /// <summary>Якщо програму перенесли в іншу папку, оновлює шлях.</summary>
        public static void Refresh()
        {
            if (Enabled) Enabled = true;
        }
    }
}
