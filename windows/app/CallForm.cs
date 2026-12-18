using System;
using System.Drawing;
using System.Windows.Forms;

namespace ContinuityBridge
{
    /// <summary>Вікно дзвінка в куті екрана. Не забирає фокус у програми, з якою ви працюєте.</summary>
    public class CallForm : Form
    {
        private readonly Label title = new Label
            { AutoSize = false, Dock = DockStyle.Top, Height = 28, Font = new Font("Segoe UI", 10) };
        private readonly Label caller = new Label
        {
            AutoSize = false, Dock = DockStyle.Top, Height = 40, AutoEllipsis = true,
            Font = new Font("Segoe UI", 15, FontStyle.Bold)
        };
        private readonly Button answer = NewButton("Відповісти");
        private readonly Button hangUp = NewButton("Відхилити");
        private readonly Button silence = NewButton("Вимкнути звук");

        /// <summary>Команда для телефону: один із типів MessageType.Call*.</summary>
        public event Action<string> Command;

        protected override bool ShowWithoutActivation { get { return true; } }

        public CallForm()
        {
            Text = "Дзвінок на телефон";
            Font = new Font("Segoe UI", 9);
            ClientSize = new Size(390, 140);
            FormBorderStyle = FormBorderStyle.FixedToolWindow;
            StartPosition = FormStartPosition.Manual;
            ShowInTaskbar = false;
            TopMost = true;
            Padding = new Padding(12, 10, 12, 10);

            var buttons = new FlowLayoutPanel { Dock = DockStyle.Bottom, Height = 44 };
            buttons.Controls.AddRange(new Control[] { answer, hangUp, silence });
            // Dock = Top: останній доданий опиняється вище
            Controls.AddRange(new Control[] { buttons, caller, title });

            answer.Click += delegate { Send(MessageType.CallAnswer); };
            hangUp.Click += delegate { Send(MessageType.CallReject); };
            silence.Click += delegate
            {
                silence.Enabled = false;
                Send(MessageType.CallSilence);
            };
        }

        private static Button NewButton(string text)
        {
            return new Button { Text = text, Width = 114, Height = 34 };
        }

        private void Send(string command)
        {
            if (Command != null) Command(command);
        }

        /// <summary>Показує новий стан дзвінка або ховає вікно, коли він завершився.</summary>
        public void ShowCall(string state, string name)
        {
            if (state != CallState.Ringing && state != CallState.Active)
            {
                Hide();
                return;
            }
            bool ringing = state == CallState.Ringing;
            if (ringing && !Visible) silence.Enabled = true;
            title.Text = ringing ? "Вхідний дзвінок" : "Розмова на телефоні";
            caller.Text = string.IsNullOrEmpty(name) ? "Номер невідомий" : name;
            answer.Visible = silence.Visible = ringing;
            hangUp.Text = ringing ? "Відхилити" : "Завершити";
            if (Visible) return;

            Rectangle area = Screen.PrimaryScreen.WorkingArea;
            Location = new Point(area.Right - Width - 16, area.Bottom - Height - 16);
            Show();
        }

        protected override void OnFormClosing(FormClosingEventArgs e)
        {
            // Хрестик лише ховає вікно, дзвінок триває далі
            if (e.CloseReason == CloseReason.UserClosing)
            {
                e.Cancel = true;
                Hide();
            }
            base.OnFormClosing(e);
        }
    }
}
