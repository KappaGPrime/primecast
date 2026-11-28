#include "micdevice.hpp"

#ifdef _WIN32
#include <windows.h>
#include <endpointvolume.h>
#include <mmdeviceapi.h>

#include <map>

namespace {

struct Endpoint {
	IAudioEndpointVolume *volume = nullptr;
	IAudioMeterInformation *meter = nullptr;
	ULONGLONG checked = 0;
};

std::map<std::string, Endpoint> cache;
IMMDeviceEnumerator *enumerator = nullptr;

std::wstring widen(const std::string &s)
{
	int n = MultiByteToWideChar(CP_UTF8, 0, s.c_str(), (int)s.size(), nullptr, 0);
	std::wstring out(n, L'\0');
	MultiByteToWideChar(CP_UTF8, 0, s.c_str(), (int)s.size(), out.data(), n);
	return out;
}

void releaseEndpoint(Endpoint &e)
{
	if (e.volume)
		e.volume->Release();
	if (e.meter)
		e.meter->Release();
	e.volume = nullptr;
	e.meter = nullptr;
}

bool openEndpoint(const std::string &id, Endpoint &e)
{
	if (!enumerator) {
		CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
		if (FAILED(CoCreateInstance(__uuidof(MMDeviceEnumerator), nullptr, CLSCTX_ALL,
					    __uuidof(IMMDeviceEnumerator), (void **)&enumerator)))
			return false;
	}
	IMMDevice *device = nullptr;
	HRESULT hr;
	if (id.empty() || id == "default")
		hr = enumerator->GetDefaultAudioEndpoint(eCapture, eConsole, &device);
	else if (id == "communications")
		hr = enumerator->GetDefaultAudioEndpoint(eCapture, eCommunications, &device);
	else
		hr = enumerator->GetDevice(widen(id).c_str(), &device);
	if (FAILED(hr) || !device)
		return false;
	device->Activate(__uuidof(IAudioEndpointVolume), CLSCTX_ALL, nullptr, (void **)&e.volume);
	device->Activate(__uuidof(IAudioMeterInformation), CLSCTX_ALL, nullptr, (void **)&e.meter);
	device->Release();
	return e.volume || e.meter;
}

} // namespace

MicDeviceState micDeviceState(const std::string &deviceId)
{
	MicDeviceState st;
	Endpoint &e = cache[deviceId];
	ULONGLONG now = GetTickCount64();
	// "Predefinito" può cambiare dispositivo: ogni 10 secondi si riapre
	bool stale = (deviceId.empty() || deviceId == "default" || deviceId == "communications") &&
		     now - e.checked > 10000;
	if ((!e.volume && !e.meter && now - e.checked > 10000) || stale) {
		releaseEndpoint(e);
		e.checked = now;
		openEndpoint(deviceId, e);
	}
	if (e.volume) {
		BOOL mute = FALSE;
		float level = 1.0f;
		if (SUCCEEDED(e.volume->GetMute(&mute)) && SUCCEEDED(e.volume->GetMasterVolumeLevelScalar(&level))) {
			st.known = true;
			st.muted = mute != FALSE;
			st.volumeZero = level < 0.005f;
		} else {
			releaseEndpoint(e);
			return st;
		}
	}
	if (e.meter) {
		float peak = 0.0f;
		if (SUCCEEDED(e.meter->GetPeakValue(&peak)))
			st.peak = peak;
	}
	return st;
}

void micDeviceRelease()
{
	for (auto &[id, e] : cache)
		releaseEndpoint(e);
	cache.clear();
	if (enumerator) {
		enumerator->Release();
		enumerator = nullptr;
	}
}

#else
MicDeviceState micDeviceState(const std::string &)
{
	return {};
}
void micDeviceRelease() {}
#endif
