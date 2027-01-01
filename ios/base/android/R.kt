package android

class R {
    object attr {
        const val state_enabled = 0x0101009e; const val state_pressed = 0x010100a7; const val state_selected = 0x010100a1; const val state_checked = 0x010100a0; const val state_checkable = 0x0101009f; const val state_focused = 0x0101009c; const val state_activated = 0x010102fe
        const val selectableItemBackground = 0x0101030e; const val selectableItemBackgroundBorderless = 0x0101045c; const val progressBarStyleHorizontal = 0x01010078; const val progressBarStyle = 0x01010077; const val colorPrimary = 0x01010433
        fun perNome(n: String) = when (n) { "state_enabled" -> state_enabled; "state_pressed" -> state_pressed; "state_selected" -> state_selected; "state_checked" -> state_checked; "state_checkable" -> state_checkable; "state_focused" -> state_focused; "state_activated" -> state_activated; else -> 0x01019999 }
    }
    object color { const val transparent = 0x0106000d; const val white = 0x0106000b; const val black = 0x0106000c; fun valore(i: Int) = when (i) { white -> -1; black -> 0xFF000000.toInt(); else -> 0 } }
    object id { const val content = 0x01020002; const val message = 0x0102000b; const val button1 = 0x01020019; const val button2 = 0x0102001a; const val button3 = 0x0102001b; const val text1 = 0x01020014 }
    object style { const val Theme_Black_NoTitleBar_Fullscreen = 0x0103000a; const val Theme_Translucent_NoTitleBar = 0x01030010 }
    object layout { const val simple_list_item_1 = 0x01090003; const val simple_spinner_item = 0x01090008 }
    object drawable { const val ic_menu_share = 0 }
    object string { const val ok = 0x0104000a; const val cancel = 0x01040000 }
}
class Manifest { object permission { const val CAMERA = "camera"; const val RECORD_AUDIO = "microfono"; const val POST_NOTIFICATIONS = "notifiche"; const val ACCESS_FINE_LOCATION = "posizione"; const val ACCESS_COARSE_LOCATION = "posizione"; const val BLUETOOTH_CONNECT = "bluetooth" } }
