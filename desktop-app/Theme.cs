namespace PcPowerDesktop;

/// <summary>휴대폰 앱과 같은 어두운 색 구성</summary>
static class Theme
{
    public static readonly Color Bg = Color.FromArgb(5, 9, 10);
    public static readonly Color Card = Color.FromArgb(14, 21, 20);
    public static readonly Color Border = Color.FromArgb(28, 38, 36);
    public static readonly Color Text = Color.FromArgb(242, 245, 244);
    public static readonly Color Sub = Color.FromArgb(154, 165, 162);
    public static readonly Color Dim = Color.FromArgb(91, 102, 100);
    public static readonly Color Green = Color.FromArgb(61, 220, 151);
    public static readonly Color Red = Color.FromArgb(242, 84, 91);
    public static readonly Color Amber = Color.FromArgb(245, 165, 36);

    public static Font UiFont(float size = 10f, FontStyle style = FontStyle.Regular) => new("Segoe UI", size, style);

    public static Button MakeButton(string text, Color? accent = null)
    {
        var b = new Button
        {
            Text = text,
            AutoSize = true,
            AutoSizeMode = AutoSizeMode.GrowAndShrink,
            FlatStyle = FlatStyle.Flat,
            BackColor = Card,
            ForeColor = accent ?? Text,
            Font = UiFont(10f, accent != null ? FontStyle.Bold : FontStyle.Regular),
            Padding = new Padding(8, 3, 8, 3),
            Margin = new Padding(3, 6, 3, 6),
            Cursor = Cursors.Hand,
            UseVisualStyleBackColor = false,
        };
        b.FlatAppearance.BorderColor = accent ?? Border;
        b.FlatAppearance.MouseOverBackColor = Border;
        b.FlatAppearance.MouseDownBackColor = Color.FromArgb(40, 52, 50);
        return b;
    }

    public static void StyleMenu(ToolStrip menu)
    {
        menu.Renderer = new ToolStripProfessionalRenderer(new DarkColors());
        menu.BackColor = Card;
        menu.ForeColor = Text;
        menu.Font = UiFont(10f);
    }

    private sealed class DarkColors : ProfessionalColorTable
    {
        public override Color ToolStripDropDownBackground => Card;
        public override Color MenuItemSelected => Border;
        public override Color MenuItemBorder => Border;
        public override Color MenuBorder => Border;
        public override Color ImageMarginGradientBegin => Card;
        public override Color ImageMarginGradientMiddle => Card;
        public override Color ImageMarginGradientEnd => Card;
        public override Color SeparatorDark => Border;
    }
}
