namespace Cip.Windows;

internal static class UiTheme
{
    internal static readonly Color Canvas = Color.FromArgb(244, 247, 250);
    internal static readonly Color Surface = Color.White;
    internal static readonly Color Border = Color.FromArgb(209, 220, 229);
    internal static readonly Color Text = Color.FromArgb(30, 43, 54);
    internal static readonly Color Muted = Color.FromArgb(96, 115, 128);
    internal static readonly Color Primary = Color.FromArgb(0, 122, 110);
    internal static readonly Color PrimaryText = Color.White;
    internal static readonly Color Danger = Color.FromArgb(176, 55, 48);
    internal static readonly Color Warning = Color.FromArgb(181, 118, 24);
    internal static readonly Color Success = Color.FromArgb(34, 139, 94);

    internal static void Apply(Form form)
    {
        form.BackColor = Canvas;
        form.Font = new Font("Segoe UI", 9F);
        ApplyToControls(form);
    }

    private static void ApplyToControls(Control root)
    {
        foreach (Control control in root.Controls)
        {
            control.ForeColor = control is Button or LinkLabel ? control.ForeColor : Text;

            if (control is GroupBox group)
            {
                group.ForeColor = Text;
                group.Font = new Font("Segoe UI", 9F, FontStyle.Bold);
            }
            else if (control is Label label)
            {
                label.ForeColor = label is { Dock: DockStyle.Fill } ? Text : Muted;
            }
            else if (control is TextBoxBase input)
            {
                input.BackColor = Surface;
                input.ForeColor = Text;
                input.BorderStyle = BorderStyle.FixedSingle;
            }
            else if (control is DataGridView grid)
            {
                grid.BackgroundColor = Canvas;
                grid.GridColor = Border;
                grid.BorderStyle = BorderStyle.None;
                grid.ColumnHeadersDefaultCellStyle.BackColor = Color.FromArgb(231, 238, 243);
                grid.ColumnHeadersDefaultCellStyle.ForeColor = Text;
                grid.ColumnHeadersDefaultCellStyle.Font = new Font("Segoe UI", 9F, FontStyle.Bold);
                grid.DefaultCellStyle.BackColor = Surface;
                grid.DefaultCellStyle.ForeColor = Text;
                grid.DefaultCellStyle.SelectionBackColor = Color.FromArgb(210, 232, 229);
                grid.DefaultCellStyle.SelectionForeColor = Text;
                grid.RowTemplate.Height = 30;
                grid.EnableHeadersVisualStyles = false;
                grid.TabStop = true;
            }
            else if (control is ListBox list)
            {
                list.BackColor = Surface;
                list.BorderStyle = BorderStyle.FixedSingle;
            }
            else if (control is Button button)
            {
                button.FlatStyle = FlatStyle.Flat;
                button.FlatAppearance.BorderSize = 1;
                button.FlatAppearance.BorderColor = Border;
                button.BackColor = Surface;
                button.ForeColor = Text;
                button.MinimumSize = new Size(96, 36);
            }

            if (control.HasChildren)
                ApplyToControls(control);
        }
    }
}
