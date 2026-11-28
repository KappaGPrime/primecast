#pragma once

#include <functional>
#include <string>
#include <vector>

// Motore del riconoscimento vocale (Windows). Riconosce solo le frasi indicate: niente dettatura
// libera, niente internet, poche false partenze.
namespace voice_engine {

struct Phrase {
	std::wstring text;
	std::wstring tag; // cosa fare quando viene riconosciuta
};

enum class Status { Listening, NoLanguage, Error };

// I richiami arrivano da thread di Windows: vanno riportati al thread dell'interfaccia.
using ResultFn = std::function<void(const std::wstring &tag, const std::wstring &text)>;
using StatusFn = std::function<void(Status status, const std::wstring &message)>;

void start(const std::vector<Phrase> &phrases, const std::wstring &language, ResultFn onResult, StatusFn onStatus);
void stop();

} // namespace voice_engine
