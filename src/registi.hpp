#pragma once

#include <functional>

class QWidget;

namespace registi {
QWidget *page();                                // elenco dei registi, per la finestra Impostazioni
int count();                                    // quanti sono (-1 = non ancora letto)
void refreshCount(std::function<void()> done);  // lo rilegge dal database
}
