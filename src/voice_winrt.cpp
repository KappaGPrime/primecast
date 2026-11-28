// Riconoscimento vocale di Windows (incluso nel sistema, funziona senza internet).
// File separato e senza Qt: le intestazioni WinRT e le macro di Qt non vanno d'accordo.
#ifdef _WIN32
#ifndef NOMINMAX
#define NOMINMAX
#endif
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <winrt/Windows.Foundation.h>
#include <winrt/Windows.Foundation.Collections.h>
#include <winrt/Windows.Globalization.h>
#include <winrt/Windows.Media.SpeechRecognition.h>
#endif

#include "voice_winrt.hpp"

#include <chrono>
#include <condition_variable>
#include <map>
#include <memory>
#include <mutex>
#include <thread>

namespace {

struct State {
	std::thread thread;
	std::mutex mutex;
	std::condition_variable cv;
	bool stop = false;
	bool completed = false;
};

std::unique_ptr<State> state;

} // namespace

void voice_engine::stop()
{
	if (!state)
		return;
	{
		std::lock_guard<std::mutex> lock(state->mutex);
		state->stop = true;
	}
	state->cv.notify_all();
	if (state->thread.joinable())
		state->thread.join();
	state.reset();
}

#ifdef _WIN32
using namespace winrt;
using namespace winrt::Windows::Media::SpeechRecognition;

void voice_engine::start(const std::vector<Phrase> &phrases, const std::wstring &language, ResultFn onResult,
			 StatusFn onStatus)
{
	stop();
	state = std::make_unique<State>();
	State *s = state.get();
	s->thread = std::thread([s, phrases, language, onResult, onStatus]() {
		try {
			winrt::init_apartment(winrt::apartment_type::multi_threaded);
		} catch (...) {
		}
		auto waitStop = [s]() {
			std::unique_lock<std::mutex> lock(s->mutex);
			s->cv.wait(lock, [s] { return s->stop; });
		};
		try {
			bool supported = false;
			for (auto const &l : SpeechRecognizer::SupportedGrammarLanguages())
				if (std::wstring(l.LanguageTag()) == language)
					supported = true;
			if (!supported) {
				onStatus(Status::NoLanguage, L"");
				waitStop();
				return;
			}
			SpeechRecognizer rec(winrt::Windows::Globalization::Language(hstring(language)));
			std::map<std::wstring, std::vector<hstring>> byTag;
			for (auto const &p : phrases)
				byTag[p.tag].push_back(hstring(p.text));
			for (auto &[tag, list] : byTag)
				rec.Constraints().Append(SpeechRecognitionListConstraint(
					single_threaded_vector<hstring>(std::move(list)), hstring(tag)));
			auto compiled = rec.CompileConstraintsAsync().get();
			if (compiled.Status() != SpeechRecognitionResultStatus::Success) {
				onStatus(Status::Error, L"compilazione " + std::to_wstring((int)compiled.Status()));
				waitStop();
				return;
			}
			auto session = rec.ContinuousRecognitionSession();
			session.AutoStopSilenceTimeout(winrt::Windows::Foundation::TimeSpan(std::chrono::hours(24)));
			auto resultToken = session.ResultGenerated(
				[onResult](SpeechContinuousRecognitionSession const &,
					   SpeechContinuousRecognitionResultGeneratedEventArgs const &args) {
					auto r = args.Result();
					if (r.Status() != SpeechRecognitionResultStatus::Success)
						return;
					auto conf = r.Confidence();
					if (conf == SpeechRecognitionConfidence::Rejected ||
					    conf == SpeechRecognitionConfidence::Low)
						return;
					auto c = r.Constraint();
					if (!c)
						return;
					onResult(std::wstring(c.Tag()), std::wstring(r.Text()));
				});
			auto doneToken = session.Completed([s](SpeechContinuousRecognitionSession const &,
							       SpeechContinuousRecognitionCompletedEventArgs const &) {
				std::lock_guard<std::mutex> lock(s->mutex);
				s->completed = true;
				s->cv.notify_all();
			});
			session.StartAsync().get();
			onStatus(Status::Listening, L"");
			while (true) {
				std::unique_lock<std::mutex> lock(s->mutex);
				s->cv.wait(lock, [s] { return s->stop || s->completed; });
				if (s->stop)
					break;
				// Si è fermato da solo (es. microfono scollegato): si riprova fra poco
				s->completed = false;
				lock.unlock();
				std::this_thread::sleep_for(std::chrono::seconds(2));
				try {
					session.StartAsync().get();
				} catch (...) {
				}
			}
			session.ResultGenerated(resultToken);
			session.Completed(doneToken);
			try {
				session.CancelAsync().get();
			} catch (...) {
			}
		} catch (hresult_error const &e) {
			onStatus(Status::Error, std::wstring(e.message()));
			waitStop();
		} catch (...) {
			onStatus(Status::Error, L"");
			waitStop();
		}
	});
}
#else
void voice_engine::start(const std::vector<Phrase> &, const std::wstring &, ResultFn, StatusFn onStatus)
{
	onStatus(Status::Error, L"solo Windows");
}
#endif
