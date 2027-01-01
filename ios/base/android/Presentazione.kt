package android.app
// Schermo finto dove Android disegna le pagine della diretta: qui basta sapere quale pagina e dove va l'immagine
class Presentation(c: android.content.Context, val d: android.view.Display) { val context = c; val window: android.view.Window? = null; fun setContentView(v: android.view.View, p: android.view.ViewGroup.LayoutParams) { vista = v }; private var vista: android.view.View? = null
    fun show() { (vista as? android.webkit.WebView)?.let { w -> d.superficie?.let { pb.ponte.sistema.altro("pagina_nascosta", listOf(w, it, d.larga, d.alta)) } } }; fun dismiss() { (vista as? android.webkit.WebView)?.let { pb.ponte.sistema.altro("pagina_nascosta_via", it) } } }
