using System;
using System.Linq;
using System.Threading;
using System.Windows.Forms;

namespace ContinuityBridge
{
    internal static class Program
    {
        [STAThread]
        private static void Main(string[] arguments)
        {
            bool first;
            using (new Mutex(true, "ContinuityBridge.Windows", out first))
            {
                if (!first)
                {
                    MessageBox.Show("Continuity Bridge уже запущено. Значок біля годинника.", "Continuity Bridge");
                    return;
                }
                Application.EnableVisualStyles();
                Application.SetCompatibleTextRenderingDefault(false);
                Application.Run(new MainForm(arguments.Contains(Autostart.BackgroundArgument)));
            }
        }
    }
}
