using System;
using System.Threading;
using System.Windows.Forms;

namespace ContinuityBridge
{
    internal static class Program
    {
        [STAThread]
        private static void Main()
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
                Application.Run(new MainForm());
            }
        }
    }
}
