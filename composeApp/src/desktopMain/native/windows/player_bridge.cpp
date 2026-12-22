#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#include <windowsx.h>
#include <d3d11.h>
#include <dxgi.h>
#include <dwmapi.h>
#include <shlobj.h>
#include <wrl.h>
#include <WebView2.h>
#include <jni.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <climits>
#include <clocale>
#include <cmath>
#include <condition_variable>
#include <cctype>
#include <cstdint>
#include <cstdlib>
#include <cstdio>
#include <cwctype>
#include <deque>
#include <functional>
#include <memory>
#include <mutex>
#include <sstream>
#include <stdexcept>
#include <string>
#include <thread>
#include <unordered_map>
#include <vector>

using Microsoft::WRL::Callback;
using Microsoft::WRL::ComPtr;

extern "C" {
typedef struct mpv_handle mpv_handle;

typedef enum mpv_format {
    MPV_FORMAT_NONE = 0,
    MPV_FORMAT_STRING = 1,
    MPV_FORMAT_OSD_STRING = 2,
    MPV_FORMAT_FLAG = 3,
    MPV_FORMAT_INT64 = 4,
    MPV_FORMAT_DOUBLE = 5,
} mpv_format;

typedef enum mpv_event_id {
    MPV_EVENT_NONE = 0,
    MPV_EVENT_SHUTDOWN = 1,
    MPV_EVENT_LOG_MESSAGE = 2,
    MPV_EVENT_END_FILE = 7,
    MPV_EVENT_VIDEO_RECONFIG = 17,
    MPV_EVENT_PROPERTY_CHANGE = 22,
} mpv_event_id;

typedef struct mpv_event_property {
    const char *name;
    mpv_format format;
    void *data;
} mpv_event_property;

typedef enum mpv_end_file_reason {
    MPV_END_FILE_REASON_ERROR = 4,
} mpv_end_file_reason;

typedef struct mpv_event_end_file {
    mpv_end_file_reason reason;
    int error;
} mpv_event_end_file;

typedef struct mpv_event_log_message {
    const char *prefix;
    const char *level;
    const char *text;
    int log_level;
} mpv_event_log_message;

typedef struct mpv_event {
    mpv_event_id event_id;
    int error;
    uint64_t reply_userdata;
    void *data;
} mpv_event;
}

namespace {

HMODULE gModule = nullptr;
constexpr UINT WM_NUVIO_TASK = WM_APP + 0x4E50;
// Reveal input captured by the low-level hooks installed while the controls
// WebView is hidden (chrome auto-hidden during playback). wParam: 0 = mouse,
// 1 = key down, 2 = key up; lParam carries the virtual-key code for keys.
constexpr UINT WM_NUVIO_REVEAL = WM_APP + 0x4E51;
constexpr UINT_PTR NUVIO_TIMER_ID = 0x4E50;

// mpv_observe_property reply_userdata ids. Property changes replace the old
// unconditional 500 ms track-list rebuild / state re-read: steady playback
// produces no property events, so the bridge does no per-tick mpv work at all
// while the chrome is hidden.
constexpr uint64_t kObserveTrackList = 1;
constexpr uint64_t kObserveAudioTrackId = 2;
constexpr uint64_t kObserveSubtitleTrackId = 3;
constexpr uint64_t kObserveSubtitleCodec = 4;
constexpr uint64_t kObservePause = 5;
constexpr uint64_t kObservePausedForCache = 6;
constexpr uint64_t kObserveEofReached = 7;
constexpr uint64_t kObserveCoreIdle = 8;
constexpr uint64_t kObserveVolume = 9;
constexpr uint64_t kObserveDuration = 10;
constexpr int MPV_LOG_LEVEL_ERROR = 20;

// Caps on waiting for the player's own UI thread during teardown. Exceeding these means that
// thread is wedged; shutdown gives up rather than blocking the caller forever.
constexpr UINT kUiTaskTimeoutMs = 2000;
constexpr UINT kShutdownJoinTimeoutMs = 3000;
constexpr double kMaxVolumePercent = 200.0;

// --- Playback input hardening (security S6, last mile before mpv) ---
// Header lines and the source URL ultimately come from addon/playlist
// content. Kotlin sanitizes, but the bridge re-checks so a CRLF-bearing
// header value can never inject extra HTTP headers, and exotic mpv
// schemes (edl:, concat:, avdevice:, lavf:) can never reach loadfile.
bool isSafePlaybackHeaderLine(const std::string &line) {
    size_t colon = line.find(':');
    if (colon == std::string::npos || colon == 0 || colon > 128) return false;
    for (size_t i = 0; i < colon; i++) {
        unsigned char c = (unsigned char)line[i];
        bool token = std::isalnum(c) || std::string("!#$%&'*+-.^_`|~").find((char)c) != std::string::npos;
        if (!token) return false;
    }
    std::string name = line.substr(0, colon);
    for (char &c : name) c = (char)std::tolower((unsigned char)c);
    if (name == "host" || name == "content-length" || name == "connection" ||
        name == "transfer-encoding" || name == "range") {
        return false;
    }
    for (size_t i = colon + 1; i < line.size(); i++) {
        unsigned char c = (unsigned char)line[i];
        if (c < 0x20 || c == 0x7f) return false; // CR/LF/control injection
    }
    return line.size() <= 8192;
}

bool isAllowedPlaybackSource(const std::string &url) {
    if (url.empty() || url.size() > 16384) return false;
    for (unsigned char c : url) {
        if (c < 0x20 || c == 0x7f) return false;
    }
    size_t schemeEnd = url.find("://");
    if (schemeEnd == std::string::npos) {
        // Local path (downloaded file) or drive-letter path; a bare
        // "scheme:" prefix (edl:, concat:) has no "//" and is rejected.
        size_t colon = url.find(':');
        if (colon == std::string::npos) return true;
        return colon == 1 && std::isalpha((unsigned char)url[0]);
    }
    std::string scheme = url.substr(0, schemeEnd);
    for (char &c : scheme) c = (char)std::tolower((unsigned char)c);
    return scheme == "http" || scheme == "https" || scheme == "rtsp" ||
        scheme == "rtsps" || scheme == "rtmp" || scheme == "rtmps" ||
        scheme == "udp" || scheme == "rtp" || scheme == "file";
}


const wchar_t *kMessageWindowClass = L"NuvioPlayerBridgeMessageWindow";
const wchar_t *kContainerWindowClass = L"NuvioPlayerBridgeContainerWindow";
constexpr DWORD kDwmwaUseImmersiveDarkMode = 20;
constexpr DWORD kDwmwaUseImmersiveDarkModeLegacy = 19;
constexpr DWORD kDwmwaWindowCornerPreference = 33;
constexpr DWORD kDwmwaBorderColor = 34;
constexpr DWORD kDwmwaCaptionColor = 35;
constexpr DWORD kDwmwaTextColor = 36;
constexpr DWORD kDwmwcpRound = 2;

struct BorderlessFullscreenState {
    LONG_PTR style = 0;
    LONG_PTR exStyle = 0;
    WINDOWPLACEMENT placement = {};
};

std::mutex gBorderlessFullscreenMutex;
std::unordered_map<HWND, BorderlessFullscreenState> gBorderlessFullscreenStates;

// Remembered so the dark chrome can be restored after leaving borderless fullscreen:
// re-adding WS_CAPTION otherwise flashes a default white title bar.
struct DwmChromeColors {
    bool darkMode = false;
    COLORREF caption = 0;
    COLORREF border = 0;
    COLORREF text = 0;
};

std::mutex gDwmChromeMutex;
std::unordered_map<HWND, DwmChromeColors> gDwmChromeColors;

struct DisplaySleepInhibitRequest {
    std::mutex mutex;
    std::condition_variable condition;
    bool stop = false;
};

std::mutex gDisplaySleepInhibitMutex;
std::shared_ptr<DisplaySleepInhibitRequest> gDisplaySleepInhibitRequest;
std::thread *gDisplaySleepInhibitThread = nullptr;

void displaySleepInhibitThreadMain(std::shared_ptr<DisplaySleepInhibitRequest> request) {
    SetThreadExecutionState(ES_CONTINUOUS | ES_DISPLAY_REQUIRED | ES_SYSTEM_REQUIRED);

    std::unique_lock<std::mutex> lock(request->mutex);
    request->condition.wait(lock, [request] { return request->stop; });
    lock.unlock();

    SetThreadExecutionState(ES_CONTINUOUS);
}

bool setDisplaySleepInhibited(bool inhibited) {
    if (inhibited) {
        std::lock_guard<std::mutex> stateLock(gDisplaySleepInhibitMutex);
        if (gDisplaySleepInhibitThread != nullptr) return true;

        auto request = std::make_shared<DisplaySleepInhibitRequest>();
        try {
            gDisplaySleepInhibitThread = new std::thread(displaySleepInhibitThreadMain, request);
            gDisplaySleepInhibitRequest = request;
            return true;
        } catch (...) {
            gDisplaySleepInhibitRequest.reset();
            return false;
        }
    }

    std::shared_ptr<DisplaySleepInhibitRequest> request;
    std::thread *threadToJoin = nullptr;
    {
        std::lock_guard<std::mutex> stateLock(gDisplaySleepInhibitMutex);
        if (gDisplaySleepInhibitThread == nullptr) return true;

        request = gDisplaySleepInhibitRequest;
        threadToJoin = gDisplaySleepInhibitThread;
        gDisplaySleepInhibitThread = nullptr;
        gDisplaySleepInhibitRequest.reset();
    }

    if (request) {
        {
            std::lock_guard<std::mutex> requestLock(request->mutex);
            request->stop = true;
        }
        request->condition.notify_all();
    }
    if (threadToJoin != nullptr) {
        if (threadToJoin->joinable()) {
            threadToJoin->join();
        }
        delete threadToJoin;
    }
    return true;
}

std::wstring toWide(const std::string &value) {
    // MultiByteToWideChar takes int lengths; refuse absurd inputs instead
    // of truncating the cast.
    if (value.empty() || value.size() > (size_t)INT_MAX) return std::wstring();
    int size = MultiByteToWideChar(CP_UTF8, 0, value.data(), (int)value.size(), nullptr, 0);
    if (size <= 0) return std::wstring();
    std::wstring result((size_t)size, L'\0');
    MultiByteToWideChar(CP_UTF8, 0, value.data(), (int)value.size(), result.data(), size);
    return result;
}

std::string toUtf8(const std::wstring &value) {
    if (value.empty() || value.size() > (size_t)INT_MAX) return std::string();
    int size = WideCharToMultiByte(CP_UTF8, 0, value.data(), (int)value.size(), nullptr, 0, nullptr, nullptr);
    if (size <= 0) return std::string();
    std::string result((size_t)size, '\0');
    WideCharToMultiByte(CP_UTF8, 0, value.data(), (int)value.size(), result.data(), size, nullptr, nullptr);
    return result;
}

// Real UTF-8 via UTF-16 (GetStringChars), NOT GetStringUTFChars: that
// returns Modified UTF-8 (CESU-8), where non-BMP characters (emoji in a
// cache/subtitle path) become invalid surrogate-pair encodings mpv
// rejects or mangles. Matches the Linux/macOS bridges.
std::string jstringToUtf8(JNIEnv *env, jstring value) {
    if (!env || !value) return std::string();
    jsize length = env->GetStringLength(value);
    if (length <= 0) return std::string();
    const jchar *chars = env->GetStringChars(value, nullptr);
    if (!chars) {
        // Pending OOM from the JNI call must not leak into later JNI use.
        if (env->ExceptionCheck()) env->ExceptionClear();
        return std::string();
    }
    std::wstring wide(reinterpret_cast<const wchar_t *>(chars), (size_t)length);
    env->ReleaseStringChars(value, chars);
    return toUtf8(wide);
}

jstring newJavaStringUtf8(JNIEnv *env, const std::string &value) {
    std::wstring wide = toWide(value);
    return env->NewString(reinterpret_cast<const jchar *>(wide.data()), (jsize)wide.size());
}

std::vector<std::string> jstringArrayToVector(JNIEnv *env, jobjectArray values) {
    std::vector<std::string> result;
    if (!values) return result;
    jsize count = env->GetArrayLength(values);
    result.reserve((size_t)count);
    for (jsize index = 0; index < count; index++) {
        jstring item = (jstring)env->GetObjectArrayElement(values, index);
        std::string value = jstringToUtf8(env, item);
        if (!value.empty()) {
            result.push_back(value);
        }
        env->DeleteLocalRef(item);
    }
    return result;
}

void throwJavaError(JNIEnv *env, const std::string &message) {
    jclass exceptionClass = env->FindClass("java/lang/IllegalStateException");
    if (exceptionClass) {
        env->ThrowNew(exceptionClass, message.c_str());
    }
}

std::string trim(const std::string &value) {
    const char *spaces = " \t\r\n";
    size_t start = value.find_first_not_of(spaces);
    if (start == std::string::npos) return std::string();
    size_t end = value.find_last_not_of(spaces);
    return value.substr(start, end - start + 1);
}

std::string lowerCopy(std::string value) {
    std::transform(value.begin(), value.end(), value.begin(), [](unsigned char ch) {
        return (char)std::tolower(ch);
    });
    return value;
}

long long steadyNowMs() {
    return (long long)std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now().time_since_epoch()
    ).count();
}

// Minimal field readers for the playerControls JSON Kotlin sends through
// updateControls(). The bridge only needs a handful of top-level booleans to
// decide whether the controls WebView may be hidden while the chrome is
// auto-hidden; a full JSON parser for that would be dead weight. First
// occurrence wins: top-level fields are emitted before the nested item
// arrays that reuse some names (e.g. isLoading), and an escaped quote inside
// a string value can never match the unescaped `"field":` pattern.
bool jsonBoolField(const std::string &json, const char *field, bool fallback) {
    std::string key = std::string("\"") + field + "\":";
    size_t index = json.find(key);
    if (index == std::string::npos) return fallback;
    size_t value = index + key.size();
    if (json.compare(value, 4, "true") == 0) return true;
    if (json.compare(value, 5, "false") == 0) return false;
    return fallback;
}

long long jsonLongField(const std::string &json, const char *field, long long fallback) {
    std::string key = std::string("\"") + field + "\":";
    size_t index = json.find(key);
    if (index == std::string::npos) return fallback;
    size_t value = index + key.size();
    size_t end = value;
    if (end < json.size() && json[end] == '-') end++;
    while (end < json.size() && json[end] >= '0' && json[end] <= '9') end++;
    if (end == value) return fallback;
    try {
        return std::stoll(json.substr(value, end - value));
    } catch (...) {
        return fallback;
    }
}

bool jsonStringFieldEmpty(const std::string &json, const char *field) {
    std::string key = std::string("\"") + field + "\":\"";
    size_t index = json.find(key);
    if (index == std::string::npos) return true;
    size_t value = index + key.size();
    return value >= json.size() || json[value] == '"';
}

COLORREF rgbIntToColorRef(jint rgb) {
    BYTE red = (BYTE)((rgb >> 16) & 0xFF);
    BYTE green = (BYTE)((rgb >> 8) & 0xFF);
    BYTE blue = (BYTE)(rgb & 0xFF);
    return RGB(red, green, blue);
}

void setDwmWindowAttribute(HWND hwnd, DWORD attribute, const void *value, DWORD valueSize) {
    (void)DwmSetWindowAttribute(hwnd, attribute, value, valueSize);
}

bool getMonitorRect(HWND hwnd, bool workArea, RECT &rect) {
    HMONITOR monitor = MonitorFromWindow(hwnd, MONITOR_DEFAULTTONEAREST);
    if (!monitor) return false;

    MONITORINFO monitorInfo = {};
    monitorInfo.cbSize = sizeof(MONITORINFO);
    if (!GetMonitorInfoW(monitor, &monitorInfo)) return false;

    rect = workArea ? monitorInfo.rcWork : monitorInfo.rcMonitor;
    const LONG width = rect.right - rect.left;
    const LONG height = rect.bottom - rect.top;
    if (width <= 0 || height <= 0) return false;

    return true;
}

RECT resolveBorderlessFullscreenRect(HWND hwnd, int x, int y, int width, int height) {
    RECT rect = {};
    if (getMonitorRect(hwnd, false, rect)) return rect;

    rect.left = x;
    rect.top = y;
    rect.right = x + std::max(1, width);
    rect.bottom = y + std::max(1, height);
    return rect;
}

void applyDwmWindowChrome(HWND hwnd, bool darkMode, COLORREF captionColor, COLORREF borderColor, COLORREF textColor) {
    if (!hwnd || !IsWindow(hwnd)) return;

    BOOL enabled = darkMode ? TRUE : FALSE;
    HRESULT darkModeResult = DwmSetWindowAttribute(
        hwnd,
        kDwmwaUseImmersiveDarkMode,
        &enabled,
        sizeof(enabled)
    );
    if (FAILED(darkModeResult)) {
        setDwmWindowAttribute(hwnd, kDwmwaUseImmersiveDarkModeLegacy, &enabled, sizeof(enabled));
    }

    setDwmWindowAttribute(hwnd, kDwmwaCaptionColor, &captionColor, sizeof(captionColor));
    setDwmWindowAttribute(hwnd, kDwmwaBorderColor, &borderColor, sizeof(borderColor));
    setDwmWindowAttribute(hwnd, kDwmwaTextColor, &textColor, sizeof(textColor));

    {
        std::lock_guard<std::mutex> lock(gDwmChromeMutex);
        gDwmChromeColors[hwnd] = DwmChromeColors{darkMode, captionColor, borderColor, textColor};
    }
}

// Re-apply the previously stored dark chrome for a window (used after leaving fullscreen).
void reapplyDwmWindowChrome(HWND hwnd) {
    DwmChromeColors colors;
    {
        std::lock_guard<std::mutex> lock(gDwmChromeMutex);
        auto it = gDwmChromeColors.find(hwnd);
        if (it == gDwmChromeColors.end()) return;
        colors = it->second;
    }
    applyDwmWindowChrome(hwnd, colors.darkMode, colors.caption, colors.border, colors.text);
}

void setBorderlessFullscreen(HWND hwnd, bool fullscreen, int x, int y, int width, int height) {
    if (!hwnd || !IsWindow(hwnd)) return;

    if (fullscreen) {
        {
            std::lock_guard<std::mutex> lock(gBorderlessFullscreenMutex);
            if (gBorderlessFullscreenStates.find(hwnd) == gBorderlessFullscreenStates.end()) {
                BorderlessFullscreenState state;
                state.style = GetWindowLongPtrW(hwnd, GWL_STYLE);
                state.exStyle = GetWindowLongPtrW(hwnd, GWL_EXSTYLE);
                state.placement.length = sizeof(WINDOWPLACEMENT);
                GetWindowPlacement(hwnd, &state.placement);
                gBorderlessFullscreenStates.emplace(hwnd, state);
            }
        }

        RECT fullscreenRect = resolveBorderlessFullscreenRect(hwnd, x, y, width, height);
        if (IsIconic(hwnd) || IsZoomed(hwnd)) {
            ShowWindow(hwnd, SW_RESTORE);
        }

        // Every step below (frame change, then the inset nudge) would otherwise repaint the window
        // while Compose is still laid out at the old framed size, and those intermediate frames are
        // what shows as a flash on the way into fullscreen. Suppress painting for the whole
        // transition and draw exactly once at the end.
        SendMessageW(hwnd, WM_SETREDRAW, FALSE, 0);

        LONG_PTR style = GetWindowLongPtrW(hwnd, GWL_STYLE);
        LONG_PTR exStyle = GetWindowLongPtrW(hwnd, GWL_EXSTYLE);
        style &= ~(LONG_PTR)(WS_CAPTION | WS_THICKFRAME);
        exStyle &= ~(LONG_PTR)(WS_EX_DLGMODALFRAME | WS_EX_WINDOWEDGE | WS_EX_CLIENTEDGE | WS_EX_STATICEDGE);
        SetWindowLongPtrW(hwnd, GWL_STYLE, style);
        SetWindowLongPtrW(hwnd, GWL_EXSTYLE, exStyle);

        SetWindowPos(
            hwnd,
            HWND_TOP,
            fullscreenRect.left,
            fullscreenRect.top,
            fullscreenRect.right - fullscreenRect.left,
            fullscreenRect.bottom - fullscreenRect.top,
            SWP_FRAMECHANGED | SWP_NOOWNERZORDER | SWP_NOACTIVATE | SWP_NOREDRAW
        );

        // Removing the caption/frame changes the client insets but NOT the outer window rect when
        // the window was previously maximized (both are the full monitor). AWT only recomputes a
        // top-level window's insets on an actual size change, so without one it keeps laying Compose
        // out at the old, inset (framed) client size, leaving an unpainted strip on the right and
        // bottom (the "white border"). Nudge the size by 1px to force AWT to recompute insets to
        // zero and re-lay-out its children to fill the borderless client.
        const int fsWidth = fullscreenRect.right - fullscreenRect.left;
        const int fsHeight = fullscreenRect.bottom - fullscreenRect.top;
        SetWindowPos(hwnd, nullptr, 0, 0, fsWidth, fsHeight - 1,
            SWP_NOMOVE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_NOOWNERZORDER | SWP_FRAMECHANGED | SWP_NOREDRAW);
        SetWindowPos(hwnd, nullptr, 0, 0, fsWidth, fsHeight,
            SWP_NOMOVE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_NOOWNERZORDER | SWP_FRAMECHANGED | SWP_NOREDRAW);

        SendMessageW(hwnd, WM_SETREDRAW, TRUE, 0);
        reapplyDwmWindowChrome(hwnd);
        RedrawWindow(hwnd, nullptr, nullptr, RDW_FRAME | RDW_INVALIDATE | RDW_ERASE | RDW_UPDATENOW | RDW_ALLCHILDREN);
        return;
    }

    BorderlessFullscreenState state;
    bool hasState = false;
    {
        std::lock_guard<std::mutex> lock(gBorderlessFullscreenMutex);
        auto iterator = gBorderlessFullscreenStates.find(hwnd);
        if (iterator != gBorderlessFullscreenStates.end()) {
            state = iterator->second;
            gBorderlessFullscreenStates.erase(iterator);
            hasState = true;
        }
    }
    if (!hasState) return;

    SetWindowLongPtrW(hwnd, GWL_STYLE, state.style);
    SetWindowLongPtrW(hwnd, GWL_EXSTYLE, state.exStyle);
    SetWindowPos(
        hwnd,
        nullptr,
        0,
        0,
        0,
        0,
        SWP_FRAMECHANGED | SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOOWNERZORDER | SWP_NOACTIVATE
    );

    // Re-adding the caption re-exposes a default (white) title bar; restore the dark chrome and
    // force a non-client redraw before the placement change so it never flashes through.
    reapplyDwmWindowChrome(hwnd);
    RedrawWindow(hwnd, nullptr, nullptr, RDW_FRAME | RDW_INVALIDATE | RDW_UPDATENOW);

    state.placement.length = sizeof(WINDOWPLACEMENT);
    const bool restoreMaximized = state.placement.showCmd == SW_SHOWMAXIMIZED;
    if (restoreMaximized) {
        WINDOWPLACEMENT normalPlacement = state.placement;
        normalPlacement.showCmd = SW_SHOWNORMAL;
        SetWindowPlacement(hwnd, &normalPlacement);
        ShowWindow(hwnd, SW_MAXIMIZE);
        return;
    }

    SetWindowPlacement(hwnd, &state.placement);
}

bool containsCaseInsensitive(const std::string &haystack, const std::string &needle) {
    return lowerCopy(haystack).find(lowerCopy(needle)) != std::string::npos;
}

std::string jsonEscape(const std::string &value) {
    std::string result;
    result.reserve(value.size() + 8);
    for (unsigned char ch : value) {
        switch (ch) {
            case '\\': result += "\\\\"; break;
            case '"': result += "\\\""; break;
            case '\b': result += "\\b"; break;
            case '\f': result += "\\f"; break;
            case '\n': result += "\\n"; break;
            case '\r': result += "\\r"; break;
            case '\t': result += "\\t"; break;
            default:
                if (ch < 0x20) {
                    char buffer[8];
                    std::snprintf(buffer, sizeof(buffer), "\\u%04x", ch);
                    result += buffer;
                } else {
                    result.push_back((char)ch);
                }
        }
    }
    return result;
}

std::wstring javaScriptStringLiteral(const std::string &value) {
    std::string escaped;
    escaped.reserve(value.size() + 8);
    escaped.push_back('"');
    escaped += jsonEscape(value);
    escaped.push_back('"');
    return toWide(escaped);
}

std::wstring moduleDirectory() {
    wchar_t buffer[MAX_PATH] = {};
    DWORD length = GetModuleFileNameW(gModule, buffer, MAX_PATH);
    if (length == 0 || length >= MAX_PATH) return std::wstring();
    std::wstring path(buffer, buffer + length);
    size_t separator = path.find_last_of(L"\\/");
    if (separator == std::wstring::npos) return std::wstring();
    return path.substr(0, separator);
}

std::string hresultMessage(const char *operation, HRESULT hr) {
    std::ostringstream builder;
    builder << operation << " failed: 0x" << std::hex << (unsigned long)hr;
    return builder.str();
}

std::wstring localAppDataDirectory(const wchar_t *name) {
    PWSTR localAppData = nullptr;
    HRESULT result = SHGetKnownFolderPath(FOLDERID_LocalAppData, KF_FLAG_CREATE, nullptr, &localAppData);
    if (FAILED(result) || !localAppData) {
        if (localAppData) CoTaskMemFree(localAppData);
        throw std::runtime_error(hresultMessage("SHGetKnownFolderPath", result));
    }
    std::wstring directory(localAppData);
    CoTaskMemFree(localAppData);
    directory += L"\\Nuvio\\";
    directory += name;
    int createResult = SHCreateDirectoryExW(nullptr, directory.c_str(), nullptr);
    if (createResult != ERROR_SUCCESS && createResult != ERROR_ALREADY_EXISTS && createResult != ERROR_FILE_EXISTS) {
        throw std::runtime_error("Failed to create Nuvio local data directory");
    }
    return directory;
}

std::wstring webViewUserDataDirectory() {
    return localAppDataDirectory(L"WebView2");
}

std::string mpvShaderCacheDirectory() {
    try {
        return toUtf8(localAppDataDirectory(L"Cache\\mpv-shaders"));
    } catch (...) {
        return std::string();
    }
}

// True only when a real NVIDIA adapter is present. RTX Video pins
// d3d11-adapter=NVIDIA and installs a d3d11vpp scaling-mode=nvidia filter;
// on an Intel/AMD-only machine (e.g. Surface Go 2) that pin/filter can break
// hwdec negotiation and disable the unified-memory fast profile, so a stored
// RTX-on preference must never reach mpv there. Enumerates every adapter (a
// hybrid laptop's default adapter is the iGPU). CreateDXGIFactory1 is loaded
// dynamically so the bridge needs no Dxgi.lib link change.
bool hasNvidiaAdapter() {
    static const bool present = []() {
        HMODULE dxgi = LoadLibraryW(L"dxgi.dll");
        if (!dxgi) {
            return false;
        }
        using CreateDXGIFactory1Fn = HRESULT(WINAPI *)(REFIID, void **);
        auto createFactory = reinterpret_cast<CreateDXGIFactory1Fn>(
            GetProcAddress(dxgi, "CreateDXGIFactory1"));
        if (!createFactory) {
            return false;
        }
        ComPtr<IDXGIFactory1> factory;
        if (FAILED(createFactory(IID_PPV_ARGS(&factory)))) {
            return false;
        }
        constexpr UINT kNvidiaVendorId = 0x10DE;
        for (UINT index = 0;; ++index) {
            ComPtr<IDXGIAdapter1> adapter;
            if (FAILED(factory->EnumAdapters1(index, &adapter)) || !adapter) {
                break;  // DXGI_ERROR_NOT_FOUND once adapters are exhausted
            }
            DXGI_ADAPTER_DESC1 desc = {};
            if (SUCCEEDED(adapter->GetDesc1(&desc)) && desc.VendorId == kNvidiaVendorId &&
                (desc.Flags & DXGI_ADAPTER_FLAG_SOFTWARE) == 0) {
                return true;
            }
        }
        return false;
    }();
    return present;
}

bool unifiedMemoryGpu() {
    static const bool unified = []() {
        ComPtr<ID3D11Device> device;
        if (FAILED(D3D11CreateDevice(nullptr, D3D_DRIVER_TYPE_HARDWARE, nullptr, 0, nullptr, 0, D3D11_SDK_VERSION, &device, nullptr, nullptr))) {
            return false;
        }
        D3D11_FEATURE_DATA_D3D11_OPTIONS2 options = {};
        return SUCCEEDED(device->CheckFeatureSupport(D3D11_FEATURE_D3D11_OPTIONS2, &options, sizeof(options))) &&
            options.UnifiedMemoryArchitecture;
    }();
    return unified;
}

// Mirrors PerformanceSettingsPlatform.detectLowEndDevice() (the heuristic that
// drives performance mode "Auto" on desktop): <=8.5 GiB RAM, or <=4 hardware
// threads with <=12 GiB, counts as low-end (both Surface Go 2 variants
// trigger). The bridge has no channel for the user's manual performance-mode
// On/Off choice without a JNI signature change through the player layer, so
// mpv buffer/thread sizing follows this hardware detection instead: a manual
// "On" on a large machine will not shrink mpv buffers, and "Off" on a Go 2
// still gets the smaller buffers (protective on 4 GB). Plumb an explicit
// lowEnd flag through startMpv if that distinction ever matters.
bool lowEndDevice() {
    static const bool lowEnd = []() {
        MEMORYSTATUSEX status = {};
        status.dwLength = sizeof(status);
        if (!GlobalMemoryStatusEx(&status)) {
            return false;
        }
        const unsigned long long gibibyte = 1024ULL * 1024ULL * 1024ULL;
        const unsigned long long totalPhys = status.ullTotalPhys;
        if (totalPhys <= 8 * gibibyte + gibibyte / 2) {
            return true;
        }
        SYSTEM_INFO systemInfo = {};
        GetSystemInfo(&systemInfo);
        const DWORD processors = systemInfo.dwNumberOfProcessors;
        return processors >= 1 && processors <= 4 && totalPhys <= 12 * gibibyte;
    }();
    return lowEnd;
}

struct MpvApi {
    using mpv_create_fn = mpv_handle *(*)();
    using mpv_initialize_fn = int (*)(mpv_handle *);
    using mpv_terminate_destroy_fn = void (*)(mpv_handle *);
    using mpv_set_option_fn = int (*)(mpv_handle *, const char *, mpv_format, void *);
    using mpv_set_option_string_fn = int (*)(mpv_handle *, const char *, const char *);
    using mpv_set_property_fn = int (*)(mpv_handle *, const char *, mpv_format, void *);
    using mpv_set_property_string_fn = int (*)(mpv_handle *, const char *, const char *);
    using mpv_get_property_fn = int (*)(mpv_handle *, const char *, mpv_format, void *);
    using mpv_command_fn = int (*)(mpv_handle *, const char **);
    using mpv_error_string_fn = const char *(*)(int);
    using mpv_free_fn = void (*)(void *);
    using mpv_wait_event_fn = mpv_event *(*)(mpv_handle *, double);
    using mpv_wakeup_fn = void (*)(mpv_handle *);
    using mpv_request_log_messages_fn = int (*)(mpv_handle *, const char *);
    using mpv_observe_property_fn = int (*)(mpv_handle *, uint64_t, const char *, mpv_format);

    HMODULE library = nullptr;
    std::once_flag loadOnce;
    std::string loadFailure;

    mpv_create_fn create = nullptr;
    mpv_initialize_fn initialize = nullptr;
    mpv_terminate_destroy_fn terminateDestroy = nullptr;
    mpv_set_option_fn setOption = nullptr;
    mpv_set_option_string_fn setOptionString = nullptr;
    mpv_set_property_fn setProperty = nullptr;
    mpv_set_property_string_fn setPropertyString = nullptr;
    mpv_get_property_fn getProperty = nullptr;
    mpv_command_fn command = nullptr;
    mpv_error_string_fn errorString = nullptr;
    mpv_free_fn freeValue = nullptr;
    mpv_wait_event_fn waitEvent = nullptr;
    mpv_wakeup_fn wakeup = nullptr;
    mpv_request_log_messages_fn requestLogMessages = nullptr;
    // Optional: if a libmpv build lacks it, the bridge falls back to
    // rebuilding track JSON on demand instead of failing to load.
    mpv_observe_property_fn observeProperty = nullptr;

    void ensureLoaded() {
        std::call_once(loadOnce, [this]() { load(); });
        if (!library) {
            throw std::runtime_error(loadFailure.empty() ? "Unable to load libmpv-2.dll." : loadFailure);
        }
    }

    std::string errorText(int error) {
        if (!errorString) return "unknown";
        const char *text = errorString(error);
        return text ? text : "unknown";
    }

    void load() {
        std::vector<std::wstring> candidates;

        wchar_t envPath[32768] = {};
        DWORD envCapacity = (DWORD)(sizeof(envPath) / sizeof(envPath[0]));
        DWORD envLength = GetEnvironmentVariableW(L"NUVIO_LIBMPV_PATH", envPath, envCapacity);
        if (envLength > 0 && envLength < envCapacity) {
            candidates.emplace_back(envPath, envPath + envLength);
        }

        std::wstring moduleDir = moduleDirectory();
        if (!moduleDir.empty()) {
            candidates.push_back(moduleDir + L"\\libmpv-2.dll");
        }
        candidates.push_back(L"libmpv-2.dll");
        candidates.push_back(L"C:\\Program Files (x86)\\Nuvio\\app\\native\\libmpv-2.dll");
        candidates.push_back(L"C:\\msys64\\ucrt64\\bin\\libmpv-2.dll");

        for (const std::wstring &candidate : candidates) {
            if (candidate.find(L'\\') != std::wstring::npos || candidate.find(L'/') != std::wstring::npos) {
                library = LoadLibraryExW(candidate.c_str(), nullptr, LOAD_WITH_ALTERED_SEARCH_PATH);
            } else {
                library = LoadLibraryW(candidate.c_str());
            }
            if (library) break;
        }

        if (!library) {
            loadFailure = "Unable to load libmpv-2.dll. Bundle it under native/windows or set NUVIO_LIBMPV_PATH.";
            return;
        }

        create = loadSymbol<mpv_create_fn>("mpv_create");
        initialize = loadSymbol<mpv_initialize_fn>("mpv_initialize");
        terminateDestroy = loadSymbol<mpv_terminate_destroy_fn>("mpv_terminate_destroy");
        setOption = loadSymbol<mpv_set_option_fn>("mpv_set_option");
        setOptionString = loadSymbol<mpv_set_option_string_fn>("mpv_set_option_string");
        setProperty = loadSymbol<mpv_set_property_fn>("mpv_set_property");
        setPropertyString = loadSymbol<mpv_set_property_string_fn>("mpv_set_property_string");
        getProperty = loadSymbol<mpv_get_property_fn>("mpv_get_property");
        command = loadSymbol<mpv_command_fn>("mpv_command");
        errorString = loadSymbol<mpv_error_string_fn>("mpv_error_string");
        freeValue = loadSymbol<mpv_free_fn>("mpv_free");
        waitEvent = loadSymbol<mpv_wait_event_fn>("mpv_wait_event");
        wakeup = loadSymbol<mpv_wakeup_fn>("mpv_wakeup");
        requestLogMessages = loadSymbol<mpv_request_log_messages_fn>("mpv_request_log_messages");
        observeProperty = reinterpret_cast<mpv_observe_property_fn>(
            GetProcAddress(library, "mpv_observe_property")
        );
    }

    template <typename T>
    T loadSymbol(const char *name) {
        FARPROC symbol = GetProcAddress(library, name);
        if (!symbol) {
            loadFailure = std::string("libmpv-2.dll is missing export ") + name + ".";
            FreeLibrary(library);
            library = nullptr;
            throw std::runtime_error(loadFailure);
        }
        return reinterpret_cast<T>(symbol);
    }
};

MpvApi &mpvApi() {
    static MpvApi api;
    api.ensureLoaded();
    return api;
}

class WindowsMpvWebPlayer;
LRESULT CALLBACK messageWindowProc(HWND hwnd, UINT message, WPARAM wParam, LPARAM lParam);
LRESULT CALLBACK containerWindowProc(HWND hwnd, UINT message, WPARAM wParam, LPARAM lParam);
LRESULT CALLBACK revealMouseHookProc(int code, WPARAM wParam, LPARAM lParam);
LRESULT CALLBACK revealKeyboardHookProc(int code, WPARAM wParam, LPARAM lParam);

// The one player (if any) whose controls WebView is currently hidden and
// which therefore owns the low-level reveal hooks. Hooks only post
// WM_NUVIO_REVEAL to that player's message window; all real work happens
// there, off the hook callback's timeout budget.
std::atomic<WindowsMpvWebPlayer *> gRevealHookPlayer = nullptr;

void registerWindowClasses() {
    static std::once_flag once;
    std::call_once(once, []() {
        WNDCLASSEXW messageClass = {};
        messageClass.cbSize = sizeof(messageClass);
        messageClass.lpfnWndProc = messageWindowProc;
        messageClass.hInstance = gModule;
        messageClass.lpszClassName = kMessageWindowClass;
        RegisterClassExW(&messageClass);

        WNDCLASSEXW containerClass = {};
        containerClass.cbSize = sizeof(containerClass);
        containerClass.style = CS_DBLCLKS;
        containerClass.lpfnWndProc = containerWindowProc;
        containerClass.hInstance = gModule;
        containerClass.hbrBackground = (HBRUSH)GetStockObject(BLACK_BRUSH);
        containerClass.lpszClassName = kContainerWindowClass;
        RegisterClassExW(&containerClass);
    });
}

std::mutex gWebView2WarmupMutex;
std::condition_variable gWebView2WarmupCv;
std::thread gWebView2WarmupThread;
DWORD gWebView2WarmupThreadId = 0;
bool gWebView2WarmupStarted = false;
bool gWebView2WarmupReady = false;
bool gWebView2WarmupSucceeded = false;

void notifyWebView2WarmupReady(bool succeeded) {
    {
        std::lock_guard<std::mutex> lock(gWebView2WarmupMutex);
        if (!gWebView2WarmupReady) {
            gWebView2WarmupReady = true;
            gWebView2WarmupSucceeded = succeeded;
        }
    }
    gWebView2WarmupCv.notify_all();
}

void runWebView2WarmupThread(std::string controlsUrl) {
    {
        std::lock_guard<std::mutex> lock(gWebView2WarmupMutex);
        gWebView2WarmupThreadId = GetCurrentThreadId();
    }
    gWebView2WarmupCv.notify_all();

    MSG queueProbe = {};
    PeekMessageW(&queueProbe, nullptr, WM_USER, WM_USER, PM_NOREMOVE);

    bool didOleInitialize = false;
    ComPtr<ICoreWebView2Environment> environment;
    ComPtr<ICoreWebView2Controller> controller;
    ComPtr<ICoreWebView2> webView;
    EventRegistrationToken messageToken = {};
    EventRegistrationToken navigationToken = {};

    HRESULT oleResult = OleInitialize(nullptr);
    didOleInitialize = SUCCEEDED(oleResult);
    if (FAILED(oleResult)) {
        notifyWebView2WarmupReady(false);
        return;
    }

    std::wstring userDataDir = webViewUserDataDirectory();
    HRESULT envCallResult = CreateCoreWebView2EnvironmentWithOptions(
        nullptr,
        userDataDir.c_str(),
        nullptr,
        Callback<ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler>(
            [&](HRESULT envResult, ICoreWebView2Environment *createdEnvironment) -> HRESULT {
                if (FAILED(envResult) || !createdEnvironment) {
                    notifyWebView2WarmupReady(false);
                    PostQuitMessage(0);
                    return S_OK;
                }

                environment = createdEnvironment;
                HRESULT controllerCallResult = createdEnvironment->CreateCoreWebView2Controller(
                    HWND_MESSAGE,
                    Callback<ICoreWebView2CreateCoreWebView2ControllerCompletedHandler>(
                        [&](HRESULT controllerResult, ICoreWebView2Controller *createdController) -> HRESULT {
                            if (FAILED(controllerResult) || !createdController) {
                                notifyWebView2WarmupReady(false);
                                PostQuitMessage(0);
                                return S_OK;
                            }

                            controller = createdController;
                            controller->put_IsVisible(FALSE);
                            createdController->get_CoreWebView2(&webView);
                            if (!webView) {
                                notifyWebView2WarmupReady(false);
                                PostQuitMessage(0);
                                return S_OK;
                            }

                            webView->add_WebMessageReceived(
                                Callback<ICoreWebView2WebMessageReceivedEventHandler>(
                                    [&](ICoreWebView2 *, ICoreWebView2WebMessageReceivedEventArgs *args) -> HRESULT {
                                        if (!args) return S_OK;
                                        PWSTR messageJson = nullptr;
                                        if (SUCCEEDED(args->get_WebMessageAsJson(&messageJson)) && messageJson) {
                                            std::wstring message(messageJson);
                                            CoTaskMemFree(messageJson);
                                            if (message.find(L"controlsReady") != std::wstring::npos) {
                                                notifyWebView2WarmupReady(true);
                                            }
                                        }
                                        return S_OK;
                                    }
                                ).Get(),
                                &messageToken
                            );

                            webView->add_NavigationCompleted(
                                Callback<ICoreWebView2NavigationCompletedEventHandler>(
                                    [&](ICoreWebView2 *, ICoreWebView2NavigationCompletedEventArgs *args) -> HRESULT {
                                        BOOL navigationSucceeded = FALSE;
                                        if (args) {
                                            args->get_IsSuccess(&navigationSucceeded);
                                        }
                                        notifyWebView2WarmupReady(navigationSucceeded == TRUE);
                                        return S_OK;
                                    }
                                ).Get(),
                                &navigationToken
                            );

                            std::wstring url = toWide(controlsUrl);
                            HRESULT navigateResult = webView->Navigate(url.c_str());
                            if (FAILED(navigateResult)) {
                                notifyWebView2WarmupReady(false);
                                PostQuitMessage(0);
                            }
                            return S_OK;
                        }
                    ).Get()
                );
                if (FAILED(controllerCallResult)) {
                    notifyWebView2WarmupReady(false);
                    PostQuitMessage(0);
                }
                return S_OK;
            }
        ).Get()
    );
    if (FAILED(envCallResult)) {
        notifyWebView2WarmupReady(false);
    } else {
        MSG msg = {};
        while (GetMessageW(&msg, nullptr, 0, 0) > 0) {
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
    }

    if (webView && messageToken.value != 0) {
        webView->remove_WebMessageReceived(messageToken);
    }
    if (webView && navigationToken.value != 0) {
        webView->remove_NavigationCompleted(navigationToken);
    }
    if (controller) {
        controller->Close();
        controller.Reset();
    }
    webView.Reset();
    environment.Reset();
    if (didOleInitialize) {
        OleUninitialize();
    }
}

bool startWebView2Warmup(const std::string &controlsUrl) {
    {
        std::lock_guard<std::mutex> lock(gWebView2WarmupMutex);
        if (!gWebView2WarmupStarted) {
            gWebView2WarmupStarted = true;
            gWebView2WarmupReady = false;
            gWebView2WarmupSucceeded = false;
            gWebView2WarmupThread = std::thread(runWebView2WarmupThread, controlsUrl);
        }
    }

    std::unique_lock<std::mutex> waitLock(gWebView2WarmupMutex);
    bool completed = gWebView2WarmupCv.wait_for(
        waitLock,
        std::chrono::seconds(5),
        []() { return gWebView2WarmupReady; }
    );
    if (!completed) return false;
    return gWebView2WarmupSucceeded;
}

void stopWebView2Warmup() {
    std::thread threadToJoin;
    DWORD threadId = 0;
    {
        std::unique_lock<std::mutex> lock(gWebView2WarmupMutex);
        if (!gWebView2WarmupStarted) return;
        gWebView2WarmupCv.wait_for(
            lock,
            std::chrono::seconds(1),
            []() { return gWebView2WarmupThreadId != 0; }
        );
        threadId = gWebView2WarmupThreadId;
    }

    if (threadId != 0) {
        PostThreadMessageW(threadId, WM_QUIT, 0, 0);
    }

    {
        std::lock_guard<std::mutex> lock(gWebView2WarmupMutex);
        if (gWebView2WarmupThread.joinable()) {
            threadToJoin = std::move(gWebView2WarmupThread);
        }
    }
    if (threadToJoin.joinable()) {
        threadToJoin.join();
    }

    {
        std::lock_guard<std::mutex> lock(gWebView2WarmupMutex);
        gWebView2WarmupStarted = false;
        gWebView2WarmupReady = false;
        gWebView2WarmupSucceeded = false;
        gWebView2WarmupThreadId = 0;
    }
}

class WindowsMpvWebPlayer : public std::enable_shared_from_this<WindowsMpvWebPlayer> {
    bool audioErrorSeen = false;
    struct InitializationState {
        std::mutex mutex;
        std::condition_variable cv;
        bool complete = false;
        std::string failure;
    };

public:
    // ClearKey keys for FFmpeg's DASH/MP4/HLS demuxers (see clearKeyLavfOptions), set before
    // initialize() starts the UI thread that reads it. Never logged.
    std::string lavfOptions;
    float initialProgressFraction = 0.0f;

    void initialize(
        HWND host,
        const std::string &sourceUrl,
        const std::vector<std::string> &headerLines,
        bool playWhenReady,
        long long initialPositionMs,
        const std::string &controlsUrl,
        JavaVM *vm,
        int decoderPriority,
        bool nvidiaRtxSuperResolutionEnabled,
        bool nvidiaRtxHdrEnabled,
        jobject sink,
        jmethodID method,
        jmethodID logMethodId
    ) {
        if (!host || !IsWindow(host)) {
            throw std::runtime_error("Unable to resolve the AWT host HWND for native playback.");
        }

        javaVm = vm;
        eventSink = sink;
        eventMethod = method;
        logMethod = logMethodId;
        hostHwnd = host;

        auto initState = std::make_shared<InitializationState>();
        auto self = shared_from_this();
        uiThread = std::thread(
            [self, sourceUrl, headerLines, playWhenReady, initialPositionMs, controlsUrl, decoderPriority, nvidiaRtxSuperResolutionEnabled, nvidiaRtxHdrEnabled, initState]() {
                self->runNativeUiThread(sourceUrl, headerLines, playWhenReady, initialPositionMs, controlsUrl, decoderPriority, nvidiaRtxSuperResolutionEnabled, nvidiaRtxHdrEnabled, initState);
            }
        );

        std::unique_lock<std::mutex> lock(initState->mutex);
        initState->cv.wait(lock, [&]() { return initState->complete; });
        if (!initState->failure.empty()) {
            lock.unlock();
            if (uiThread.joinable()) {
                uiThread.join();
            }
            throw std::runtime_error(initState->failure);
        }
    }

    // Waits a bounded time for a thread to finish, then gives up and detaches it. Shutdown must
    // always complete: a thread that never returns must not strand the player's windows alive.
    static void joinOrDetach(std::thread &thread) {
        if (!thread.joinable()) return;
        auto finished = std::make_shared<std::atomic_bool>(false);
        std::thread waiter([worker = std::move(thread), finished]() mutable {
            worker.join();
            finished->store(true);
        });
        const auto deadline = std::chrono::steady_clock::now() + std::chrono::milliseconds(kShutdownJoinTimeoutMs);
        while (!finished->load() && std::chrono::steady_clock::now() < deadline) {
            std::this_thread::sleep_for(std::chrono::milliseconds(10));
        }
        if (finished->load()) {
            waiter.join();
        } else {
            waiter.detach();
        }
    }

    void shutdown() {
        if (shuttingDown.exchange(true)) {
            return;
        }

        // Hide the player's window immediately, asynchronously, before anything below can block.
        // If the UI thread has stopped pumping, the steps after this can stall and the window is
        // then never destroyed, leaving a zombie child sitting over the AWT host that swallows
        // every mouse and key event while video keeps playing. SWP_ASYNCWINDOWPOS posts rather
        // than sends, so it cannot block on the stalled thread.
        if (containerHwnd && IsWindow(containerHwnd)) {
            SetWindowPos(
                containerHwnd, nullptr, 0, 0, 0, 0,
                SWP_HIDEWINDOW | SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_ASYNCWINDOWPOS
            );
        }

        sendUiTask([self = shared_from_this()]() {
            self->cleanupUiResources();
            PostQuitMessage(0);
        });

        stopping.store(true);
        {
            std::lock_guard<std::mutex> lock(mpvMutex);
            if (mpv && mpvApi().wakeup) {
                mpvApi().wakeup(mpv);
            }
        }
        // Bounded: if a thread will not finish we detach rather than block dispose forever.
        joinOrDetach(eventThread);
        {
            std::lock_guard<std::mutex> lock(mpvMutex);
            if (mpv) {
                mpvApi().terminateDestroy(mpv);
                mpv = nullptr;
            }
        }
        if (GetCurrentThreadId() != uiThreadId) {
            joinOrDetach(uiThread);
        }

        if (eventSink) {
            bool didAttach = false;
            JNIEnv *env = jniEnvDidAttach(&didAttach);
            if (env) {
                env->DeleteGlobalRef(eventSink);
            }
            if (didAttach) {
                javaVm->DetachCurrentThread();
            }
            eventSink = nullptr;
        }
        eventMethod = nullptr;
        logMethod = nullptr;
        javaVm = nullptr;
    }

    void processUiTasks() {
        std::deque<std::function<void()>> tasks;
        {
            std::lock_guard<std::mutex> lock(uiTaskMutex);
            tasks.swap(uiTasks);
        }
        for (auto &task : tasks) {
            task();
        }
    }

    // 500 ms tick. This used to unconditionally re-layout the native windows
    // (SetWindowPos x2 + WebView2 put_Bounds/put_IsVisible) and rebuild +
    // ExecuteScript the full controls state including both track lists,
    // even with the chrome auto-hidden for a whole film. Now:
    //  - layout is change-gated (rect compares only; a forced z-order /
    //    visibility re-assert every 5 s covers drift),
    //  - with the WebView hidden the tick does nothing but that 5 s safety
    //    check: no mpv reads, no JSON, no script, no DWM overlay blend,
    //  - with the chrome visible it sends the scalar progress update
    //    (track JSON comes from the observe-invalidated cache, and an
    //    unchanged script — paused/idle — is not re-sent).
    // State changes that matter between ticks (pause, buffering, track
    // list, volume, duration) arrive via mpv_observe_property instead.
    void onTimer() {
        if (shuttingDown.load()) return;
        timerTickCount++;
        const bool safetyTick = timerTickCount % 10 == 0;
        if (webViewHidden) {
            if (safetyTick) {
                layoutNativeSubviews(false, true);
                if (!awaitingHiddenKeyUp) uninstallRevealHooks();
            }
            return;
        }
        if (safetyTick && (revealMouseHook || revealKeyboardHook) &&
            (!awaitingHiddenKeyUp || steadyNowMs() - hiddenKeyDownAtMs > 60000)) {
            // Hooks outlived the hidden state (e.g. key-up went to another
            // app after alt-tab): never leave system-wide hooks installed.
            uninstallRevealHooks();
        }
        layoutNativeSubviews(false, safetyTick);
        maybeHideWebView();
        if (!webViewHidden) {
            syncControls();
        }
    }

    void updateControlsJson(const std::string &controlsJson) {
        if (controlsJson.empty()) return;
        updateChromeHideEligibility(controlsJson);
        {
            std::lock_guard<std::mutex> lock(controlsMutex);
            pendingControlsJson = controlsJson;
        }
        // Visibility first, then the JS state flush: a skip/next-episode/
        // error prompt must never render into a still-hidden WebView.
        postUiTask([self = shared_from_this()]() {
            self->applyChromeHideEligibility();
            self->flushPendingControlsJsonIfReady();
        });
    }

    void requestFocus() {
        postUiTask([self = shared_from_this()]() {
            // Focus was asked for explicitly (window reactivated, fullscreen
            // change): a hidden WebView cannot take keyboard focus, so
            // reveal it and give the chrome a grace period before the
            // auto-hide eligibility can hide it again.
            if (self->webViewHidden) {
                self->suppressHideUntilMs = steadyNowMs() + 1500;
                self->showWebViewIfHidden();
                self->syncControls(true);
            }
            self->focusNativeControls();
        });
    }

    void beginWindowDrag() {
        if (!containerHwnd) return;
        HWND rootWindow = GetAncestor(containerHwnd, GA_ROOT);
        if (!rootWindow || !IsWindow(rootWindow)) return;
        ReleaseCapture();
        POINT pt;
        GetCursorPos(&pt);
        PostMessageW(rootWindow, WM_NCLBUTTONDOWN, HTCAPTION, MAKELPARAM(pt.x, pt.y));
    }

    void beginWindowResize(int hitTest) {
        if (!containerHwnd) return;
        HWND rootWindow = GetAncestor(containerHwnd, GA_ROOT);
        if (!rootWindow || !IsWindow(rootWindow)) return;
        ReleaseCapture();
        POINT pt;
        GetCursorPos(&pt);
        PostMessageW(rootWindow, WM_NCLBUTTONDOWN, hitTest, MAKELPARAM(pt.x, pt.y));
    }

    void notifyNativeResizeStarted() {
        postUiTask([self = shared_from_this()]() {
            if (self->shuttingDown.load() || !self->webView) return;
            self->webView->ExecuteScript(
                L"window.nuvioNativeViewportChanged ? window.nuvioNativeViewportChanged() : document.getElementById('playerRoot')?.classList.add('native-resizing');",
                nullptr
            );
        });
    }

    void notifyNativeResizeEnded() {
        postUiTask([self = shared_from_this()]() {
            if (self->shuttingDown.load() || !self->webView) return;
            self->webView->ExecuteScript(
                L"window.nuvioNativeResizeEnded ? window.nuvioNativeResizeEnded() : document.getElementById('playerRoot')?.classList.remove('native-resizing');",
                nullptr
            );
        });
    }

    void syncNativeBounds(int width, int height) {
        if (shuttingDown.load() || width <= 0 || height <= 0) return;
        // Change-gated like layoutNativeSubviews: identical bounds must not
        // re-issue SetWindowPos over the presenting video surface.
        if (width == lastLayoutWidth && height == lastLayoutHeight) return;
        if (hostHwnd && IsWindow(hostHwnd)) {
            SetWindowPos(hostHwnd, nullptr, 0, 0, width, height,
                         SWP_NOZORDER | SWP_NOACTIVATE | SWP_NOCOPYBITS);
        }
        if (containerHwnd && IsWindow(containerHwnd)) {
            SetWindowPos(containerHwnd, nullptr, 0, 0, width, height,
                         SWP_NOZORDER | SWP_NOACTIVATE | SWP_NOCOPYBITS);
        }
        layoutNativeSubviewsAsync();
    }

    void layoutNativeSubviewsAsync() {
        if (layoutSubviewsPending.exchange(true)) {
            return;
        }
        postUiTask([self = shared_from_this()]() {
            self->layoutSubviewsPending.store(false);
            if (self->shuttingDown.load()) return;
            self->layoutNativeSubviews();
        });
    }

    // Synchronous, truthful reparent: returns true only once the container
    // is actually parented to newHost. The old version fire-and-forgot via
    // sendUiTask and Kotlin read "no exception" as success, so a shutting
    // down / invalid player left the PiP window open with video nowhere,
    // and a failed restore disposed the window holding the surface.
    bool reparentSurface(HWND newHost) {
        if (!newHost || !IsWindow(newHost) || shuttingDown.load()) return false;

        struct ReparentState {
            std::mutex mutex;
            std::condition_variable doneCv;
            bool done = false;
            bool aborted = false;
            bool result = false;
        };
        auto state = std::make_shared<ReparentState>();
        auto run = [self = shared_from_this(), newHost, state]() {
            // Holding the state mutex for the whole move closes the timeout
            // race: either the caller aborts first (we see it and do
            // nothing) or we finish first (caller waits on the mutex and
            // reads the real result). A late task can never move the
            // surface after the caller was told it failed.
            std::lock_guard<std::mutex> lock(state->mutex);
            if (state->aborted) return;
            state->done = true;
            if (self->shuttingDown.load() || !IsWindow(newHost) ||
                !self->containerHwnd || !IsWindow(self->containerHwnd)) {
                state->doneCv.notify_all();
                return;
            }
            LONG_PTR hostStyle = GetWindowLongPtrW(newHost, GWL_STYLE);
            hostStyle |= WS_CLIPCHILDREN;
            SetWindowLongPtrW(newHost, GWL_STYLE, hostStyle);
            SetParent(self->containerHwnd, newHost);
            if (GetParent(self->containerHwnd) != newHost) {
                state->doneCv.notify_all();
                return;
            }
            self->hostHwnd = newHost;
            LONG_PTR style = GetWindowLongPtrW(self->containerHwnd, GWL_STYLE);
            style |= WS_CHILD;
            style &= ~WS_POPUP;
            SetWindowLongPtrW(self->containerHwnd, GWL_STYLE, style);
            // New host (PiP in/out): cached layout no longer describes the
            // surface, and PiP chrome must never stay hidden.
            self->invalidateLayoutCache();
            self->suppressHideUntilMs = steadyNowMs() + 1500;
            self->showWebViewIfHidden();
            self->layoutNativeSubviews(true);
            ShowWindow(self->containerHwnd, SW_SHOW);
            self->focusNativeControls();
            state->result = true;
            state->doneCv.notify_all();
        };

        if (GetCurrentThreadId() == uiThreadId || !messageHwnd) {
            run();
            return state->result;
        }
        postUiTask(run);
        if (shuttingDown.load()) {
            // postUiTask drops tasks once shutting down; don't wait out the
            // timeout for a task that will never run. If it is already
            // running, this lock waits for it and done is set.
            std::lock_guard<std::mutex> lock(state->mutex);
            if (!state->done) state->aborted = true;
            return state->result;
        }
        // Wake the UI thread now instead of waiting for its next pump.
        SendMessageTimeoutW(
            messageHwnd, WM_NUVIO_TASK, 0, 0,
            SMTO_ABORTIFHUNG | SMTO_NORMAL, kUiTaskTimeoutMs, nullptr
        );
        std::unique_lock<std::mutex> lock(state->mutex);
        if (!state->doneCv.wait_for(
                lock, std::chrono::milliseconds(kUiTaskTimeoutMs),
                [&]() { return state->done; })) {
            state->aborted = true;
            return false;
        }
        return state->result;
    }

    void setPaused(bool paused) {
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return;
        int flag = paused ? 1 : 0;
        mpvApi().setProperty(mpv, "pause", MPV_FORMAT_FLAG, &flag);
    }

    bool isPaused() {
        return flagProperty("pause", true);
    }

    void seekToMilliseconds(long long positionMs) {
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return;
        std::string seconds = std::to_string((double)positionMs / 1000.0);
        // Large jumps (scrub across the timeline, 60 s PageUp/Down) seek to
        // the nearest keyframe: exact seeks decode from the previous
        // keyframe and are the slow path on low-end hardware. Small/fine
        // seeks stay exact.
        double current = 0.0;
        mpvApi().getProperty(mpv, "time-pos", MPV_FORMAT_DOUBLE, &current);
        bool largeJump = std::fabs((double)positionMs / 1000.0 - current) >= 60.0;
        const char *command[] = {"seek", seconds.c_str(),
                                 largeJump ? "absolute" : "absolute+exact", nullptr};
        mpvApi().command(mpv, command);
    }

    void seekByMilliseconds(long long offsetMs) {
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return;
        std::string seconds = std::to_string((double)offsetMs / 1000.0);
        const char *command[] = {"seek", seconds.c_str(),
                                 std::llabs(offsetMs) >= 60000 ? "relative" : "relative+exact",
                                 nullptr};
        mpvApi().command(mpv, command);
    }

    void setSpeed(double speed) {
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return;
        double clamped = std::max(0.25, std::min(4.0, speed));
        mpvApi().setProperty(mpv, "speed", MPV_FORMAT_DOUBLE, &clamped);
    }

    double speed() {
        return doubleProperty("speed", 1.0);
    }

    void adjustVolume(double delta) {
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return;
        double current = 100.0;
        mpvApi().getProperty(mpv, "volume", MPV_FORMAT_DOUBLE, &current);
        double next = std::max(0.0, std::min(kMaxVolumePercent, current + delta));
        mpvApi().setProperty(mpv, "volume", MPV_FORMAT_DOUBLE, &next);
    }

    void setVolume(double level) {
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return;
        double next = std::max(0.0, std::min(kMaxVolumePercent, level * 100.0));
        mpvApi().setProperty(mpv, "volume", MPV_FORMAT_DOUBLE, &next);
    }

    double volume() {
        return std::max(0.0, std::min(kMaxVolumePercent, doubleProperty("volume", 100.0))) / 100.0;
    }

    void setResizeMode(int mode) {
        switch (mode) {
            case 1:
            case 2:
                setStringProperty("keepaspect", "yes");
                setStringProperty("panscan", "1.0");
                setStringProperty("video-unscaled", "no");
                break;
            case 3:
                setStringProperty("keepaspect", "no");
                setStringProperty("panscan", "0.0");
                setStringProperty("video-unscaled", "no");
                break;
            default:
                setStringProperty("keepaspect", "yes");
                setStringProperty("panscan", "0.0");
                setStringProperty("video-unscaled", "no");
                break;
        }
    }

    long long durationMs() {
        return (long long)std::llround(doubleProperty("duration", 0.0) * 1000.0);
    }

    long long positionMs() {
        return (long long)std::llround(doubleProperty("time-pos", 0.0) * 1000.0);
    }

    long long bufferedPositionMs() {
        double buffered = rawPositionSeconds() + cacheAheadSeconds();
        return (long long)std::llround(std::max(buffered, 0.0) * 1000.0);
    }

    bool isLoading() {
        bool paused = isPaused();
        bool eofReached = isEnded();
        bool idle = flagProperty("core-idle", true);
        bool bufferingCache = flagProperty("paused-for-cache", false);
        bool fileReady = doubleProperty("duration", 0.0) > 0.0 || int64Property("track-list/count", 0) > 0;
        return !fileReady || (idle && !paused && !eofReached) || bufferingCache;
    }

    bool isEnded() {
        return flagProperty("eof-reached", false);
    }

    std::string mpvStringProperty(const char *name) {
        return stringProperty(name, "");
    }

    bool mpvSetStringProperty(const char *name, const std::string &value) {
        return setStringProperty(name, value);
    }

    static const char *mpvLogLevelFromEnv() {
        const char *debug = std::getenv("NUVIO_DEBUG");
        if ((debug != nullptr && std::string(debug) == "1") ||
            std::getenv("NUVIO_BRIDGE_DEBUG") != nullptr) {
            return "info";
        }
        return "warn";
    }

    // In-app debug capture toggle: info while capturing, env floor after.
    void setLogLevel(bool verbose) {
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return;
        if (mpvApi().requestLogMessages) {
            (void)mpvApi().requestLogMessages(mpv, verbose ? "info" : mpvLogLevelFromEnv());
        }
    }

    // Cached track JSON. Rebuilt only when mpv signals a track-list / aid /
    // sid change (mpv_observe_property) or a selection made through this
    // bridge invalidates it synchronously — the latter covers a caller that
    // selects a track and immediately re-reads the list before the property
    // event is drained. Without observe support the cache stays disabled
    // and every call rebuilds, exactly as before.
    std::string audioTracksJson() {
        if (!trackCacheEnabled.load()) return tracksJsonForType("audio");
        std::lock_guard<std::mutex> lock(trackCacheMutex);
        if (audioTracksDirty.exchange(false)) {
            cachedAudioTracksJson = tracksJsonForType("audio");
        }
        return cachedAudioTracksJson;
    }

    std::string subtitleTracksJson() {
        if (!trackCacheEnabled.load()) return tracksJsonForType("sub");
        std::lock_guard<std::mutex> lock(trackCacheMutex);
        if (subtitleTracksDirty.exchange(false)) {
            cachedSubtitleTracksJson = tracksJsonForType("sub");
        }
        return cachedSubtitleTracksJson;
    }

    void invalidateTrackCache() {
        audioTracksDirty.store(true);
        subtitleTracksDirty.store(true);
        subtitleOverrideDirty.store(true);
    }

    void selectAudioTrackId(int trackId) {
        invalidateTrackCache();
        {
            std::lock_guard<std::mutex> lock(mpvMutex);
            if (!mpv) return;
            if (trackId < 0) {
                mpvApi().setPropertyString(mpv, "aid", "no");
            } else {
                int64_t id = trackId;
                mpvApi().setProperty(mpv, "aid", MPV_FORMAT_INT64, &id);
            }
        }
        invalidateTrackCache();
    }

    void setAudioLanguages(const std::string &languages) {
        invalidateTrackCache();
        {
            std::lock_guard<std::mutex> lock(mpvMutex);
            if (!mpv) return;
            mpvApi().setPropertyString(mpv, "alang", languages.c_str());
            mpvApi().setPropertyString(mpv, "aid", "auto");
        }
        invalidateTrackCache();
    }

    void selectSubtitleTrackId(int trackId) {
        invalidateTrackCache();
        {
            std::lock_guard<std::mutex> lock(mpvMutex);
            if (!mpv) return;
            if (trackId < 0) {
                mpvApi().setPropertyString(mpv, "sid", "no");
            } else {
                int64_t id = trackId;
                mpvApi().setProperty(mpv, "sid", MPV_FORMAT_INT64, &id);
            }
        }
        invalidateTrackCache();
    }

    void addSubtitleUrl(const std::string &url) {
        if (url.empty()) return;
        invalidateTrackCache();
        command({"sub-add", url, "select"});
        invalidateTrackCache();
    }

    void removeExternalSubtitles() {
        removeExternalSubtitleTracks();
        setStringProperty("sid", "no");
        invalidateTrackCache();
    }

    void removeExternalSubtitlesAndSelect(int trackId) {
        removeExternalSubtitleTracks();
        if (trackId >= 0) {
            selectSubtitleTrackId(trackId);
        } else {
            setStringProperty("sid", "no");
        }
        invalidateTrackCache();
    }

    void setSubtitleVisible(bool visible) {
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return;
        mpvApi().setPropertyString(mpv, "sub-visibility", visible ? "yes" : "no");
    }

    void setSubtitleDelayMs(int delayMs) {
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return;
        int clamped = std::max(-60000, std::min(60000, delayMs));
        double delaySeconds = (double)clamped / 1000.0;
        mpvApi().setProperty(mpv, "sub-delay", MPV_FORMAT_DOUBLE, &delaySeconds);
    }

    void applySubtitleAppearance(
        const std::string &font,
        const std::string &fontsDir,
        const std::string &shadowColor,
        double shadowOffset,
        double shadowBlur
    ) {
        // Per-field dedupe, mirroring applySubtitleStyle: this is reapplied on
        // every controls show/hide (lift-subtitles) and track change, and
        // re-setting sub-font/sub-fonts-dir forces libass to re-resolve the
        // font and re-rasterise the current cue even when nothing changed.
        std::lock_guard<std::mutex> styleLock(subtitleStyleMutex);
        bool firstApply = !hasAppliedSubtitleAppearance;
        // Only cache a field once mpv accepted it, so an apply that lands
        // before mpv exists is retried in full on the next call.
        if (!fontsDir.empty() && (firstApply || appliedSubtitleFontsDir != fontsDir) &&
            setStringProperty("sub-fonts-dir", fontsDir)) {
            appliedSubtitleFontsDir = fontsDir;
        }
        if ((firstApply || appliedSubtitleFont != font) && setStringProperty("sub-font", font)) {
            appliedSubtitleFont = font;
        }
        if ((firstApply || appliedSubtitleShadowColor != shadowColor) &&
            setStringProperty("sub-shadow-color", shadowColor)) {
            appliedSubtitleShadowColor = shadowColor;
        }
        bool offsetChanged = firstApply || appliedSubtitleShadowOffset != shadowOffset;
        bool blurChanged = firstApply || appliedSubtitleShadowBlur != shadowBlur;
        if (offsetChanged || blurChanged) {
            std::lock_guard<std::mutex> lock(mpvMutex);
            if (!mpv) return;
            if (offsetChanged) {
                mpvApi().setProperty(mpv, "sub-shadow-offset", MPV_FORMAT_DOUBLE, &shadowOffset);
                appliedSubtitleShadowOffset = shadowOffset;
            }
            if (blurChanged) {
                mpvApi().setProperty(mpv, "sub-blur", MPV_FORMAT_DOUBLE, &shadowBlur);
                appliedSubtitleShadowBlur = shadowBlur;
            }
        }
        hasAppliedSubtitleAppearance = !font.empty() && appliedSubtitleFont == font;
    }

    void applySubtitleStyle(
        const std::string &textColor,
        const std::string &backgroundColor,
        const std::string &outlineColor,
        double outlineSize,
        bool bold,
        double fontSize,
        int subPos,
        bool useLibass,
        bool stripSdh
    ) {
        std::lock_guard<std::mutex> styleLock(subtitleStyleMutex);
        double size = std::max(18.0, std::min(120.0, fontSize));
        int64_t position = std::max(0, std::min(150, subPos));
        double outline = std::max(0.0, std::min(8.0, outlineSize));
        std::string resolvedTextColor = textColor.empty() ? "#FFFFFFFF" : textColor;
        std::string resolvedBackgroundColor = backgroundColor.empty() ? "#00000000" : backgroundColor;
        std::string resolvedOutlineColor = outlineColor.empty() ? "#FF000000" : outlineColor;

        bool firstApply = !hasAppliedSubtitleStyle;
        bool modeChanged = firstApply || appliedSubtitleUseLibass != useLibass;
        bool sizeChanged = firstApply || appliedSubtitleFontSize != size;
        bool boldChanged = firstApply || appliedSubtitleBold != bold;
        bool textColorChanged = firstApply || appliedSubtitleTextColor != resolvedTextColor;
        bool backgroundColorChanged = firstApply || appliedSubtitleBackgroundColor != resolvedBackgroundColor;
        bool outlineColorChanged = firstApply || appliedSubtitleOutlineColor != resolvedOutlineColor;
        bool outlineSizeChanged = firstApply || appliedSubtitleOutlineSize != outline;
        bool stripSdhChanged = firstApply || appliedSubtitleStripSdh != stripSdh;

        appliedSubtitleUseLibass = useLibass;
        appliedSubtitleBold = bold;
        appliedSubtitleFontSize = size;
        appliedSubtitleRawPosition = position;
        hasAppliedSubtitleStyle = true;

        bool assModeChanged = syncSubtitleTrackOverrideLocked(firstApply);

        if (firstApply || sizeChanged || assModeChanged) {
            std::lock_guard<std::mutex> lock(mpvMutex);
            if (!mpv) return;
            mpvApi().setProperty(mpv, "sub-font-size", MPV_FORMAT_DOUBLE, &size);
        }

        {
            if (modeChanged || assModeChanged || textColorChanged) {
                setStringProperty("sub-color", resolvedTextColor);
            }
            if (modeChanged || assModeChanged || backgroundColorChanged) {
                setStringProperty("sub-back-color", resolvedBackgroundColor);
                setStringProperty(
                    "sub-border-style",
                    resolvedBackgroundColor.rfind("#00", 0) == 0 ? "outline-and-shadow" : "background-box"
                );
            }
            if (modeChanged || assModeChanged || outlineColorChanged) {
                setStringProperty("sub-outline-color", resolvedOutlineColor);
            }
            if (modeChanged || assModeChanged || boldChanged) {
                setStringProperty("sub-bold", bold ? "yes" : "no");
            }
            if (modeChanged || assModeChanged || outlineSizeChanged) {
                std::lock_guard<std::mutex> lock(mpvMutex);
                if (!mpv) return;
                mpvApi().setProperty(mpv, "sub-outline-size", MPV_FORMAT_DOUBLE, &outline);
            }
        }
        if (stripSdhChanged) {
            setStringProperty("sub-filter-sdh", stripSdh ? "yes" : "no");
            setStringProperty("sub-filter-sdh-harder", stripSdh ? "yes" : "no");
        }

        appliedSubtitleTextColor = resolvedTextColor;
        appliedSubtitleBackgroundColor = resolvedBackgroundColor;
        appliedSubtitleOutlineColor = resolvedOutlineColor;
        appliedSubtitleOutlineSize = outline;
        appliedSubtitleStripSdh = stripSdh;
    }

    void syncSubtitleTrackOverride() {
        std::lock_guard<std::mutex> styleLock(subtitleStyleMutex);
        if (!hasAppliedSubtitleStyle) return;
        syncSubtitleTrackOverrideLocked(false);
    }

private:
    bool syncSubtitleTrackOverrideLocked(bool force) {
        std::string subCodec = lowerCopy(trim(stringProperty("current-tracks/sub/codec", "")));
        bool isAss = subCodec == "ass" || subCodec == "ssa";
        double assScale = appliedSubtitleFontSize / 54.0;
        std::string assOverride = !isAss
            ? "no"
            : (!appliedSubtitleUseLibass ? "force" : (std::abs(assScale - 1.0) <= 0.001 ? "no" : "scale"));
        double effectiveScale = assOverride == "scale" ? assScale : 1.0;
        int64_t effectivePosition = assOverride == "scale" ? 100 : appliedSubtitleRawPosition;
        std::string styleOverride = assOverride == "force"
            ? (appliedSubtitleBold ? "Bold=1" : "Bold=0")
            : "";

        bool overrideChanged = force || appliedSubtitleAssOverride != assOverride;
        bool styleOverrideChanged = force || overrideChanged || appliedSubtitleAssStyleOverride != styleOverride;
        bool scaleChanged = force || appliedSubtitleScale != effectiveScale;
        bool positionChanged = force || appliedSubtitlePosition != effectivePosition;

        if (overrideChanged) {
            setStringProperty("sub-ass-override", assOverride);
        }
        if (styleOverrideChanged) {
            std::lock_guard<std::mutex> lock(mpvMutex);
            if (!mpv) return overrideChanged;
            const char *styleOverridesCommand[] = {
                "change-list",
                "sub-ass-style-overrides",
                styleOverride.empty() ? "clr" : "set",
                styleOverride.empty() ? "" : styleOverride.c_str(),
                nullptr
            };
            mpvApi().command(mpv, styleOverridesCommand);
        }
        if (scaleChanged || positionChanged) {
            std::lock_guard<std::mutex> lock(mpvMutex);
            if (!mpv) return overrideChanged;
            if (scaleChanged) {
                mpvApi().setProperty(mpv, "sub-scale", MPV_FORMAT_DOUBLE, &effectiveScale);
            }
            if (positionChanged) {
                mpvApi().setProperty(mpv, "sub-pos", MPV_FORMAT_INT64, &effectivePosition);
            }
        }

        appliedSubtitleTrackCodec = subCodec;
        appliedSubtitleAssOverride = assOverride;
        appliedSubtitleAssStyleOverride = styleOverride;
        appliedSubtitleScale = effectiveScale;
        appliedSubtitlePosition = effectivePosition;
        return overrideChanged;
    }
    HWND hostHwnd = nullptr;
    HWND containerHwnd = nullptr;
    HWND messageHwnd = nullptr;
    DWORD uiThreadId = 0;
    bool didOleInitialize = false;
    std::thread uiThread;

    ComPtr<ICoreWebView2Environment> environment;
    ComPtr<ICoreWebView2Controller> controller;
    ComPtr<ICoreWebView2> webView;
    EventRegistrationToken messageToken = {};
    EventRegistrationToken acceleratorToken = {};

    std::mutex uiTaskMutex;
    std::deque<std::function<void()>> uiTasks;

    std::mutex mpvMutex;
    mpv_handle *mpv = nullptr;
    std::thread eventThread;
    std::atomic_bool stopping = false;
    bool rtxSuperResolution = false;
    bool rtxHdr = false;
    std::string appliedVideoFilter;
    std::atomic_bool shuttingDown = false;
    std::atomic_bool hwdecLogged = false;  // one-shot log for hwdec-current

    std::mutex subtitleStyleMutex;
    bool hasAppliedSubtitleStyle = false;
    bool appliedSubtitleUseLibass = false;
    std::string appliedSubtitleTextColor;
    std::string appliedSubtitleBackgroundColor;
    std::string appliedSubtitleOutlineColor;
    double appliedSubtitleOutlineSize = 0.0;
    bool appliedSubtitleBold = false;
    double appliedSubtitleFontSize = 0.0;
    int64_t appliedSubtitleRawPosition = 90;
    int64_t appliedSubtitlePosition = 0;
    double appliedSubtitleScale = 1.0;
    std::string appliedSubtitleTrackCodec;
    std::string appliedSubtitleAssOverride;
    std::string appliedSubtitleAssStyleOverride;
    bool appliedSubtitleStripSdh = false;
    bool hasAppliedSubtitleAppearance = false;
    std::string appliedSubtitleFont;
    std::string appliedSubtitleFontsDir;
    std::string appliedSubtitleShadowColor;
    double appliedSubtitleShadowOffset = 0.0;
    double appliedSubtitleShadowBlur = 0.0;

    JavaVM *javaVm = nullptr;
    jobject eventSink = nullptr;
    jmethodID eventMethod = nullptr;
    jmethodID logMethod = nullptr;

    std::atomic_bool controlsWebReady = false;
    std::atomic_bool layoutSubviewsPending = false;
    std::mutex controlsMutex;
    std::string pendingControlsJson;
    double initialStartSeconds = 0.0;

    // Track JSON cache (see audioTracksJson). Dirty flags are atomics so
    // invalidation from mpv's event thread or a selection holding mpvMutex
    // never takes trackCacheMutex; rebuilds serialize on it and then take
    // mpvMutex per property read, so lock order is always cache -> mpv.
    std::mutex trackCacheMutex;
    std::string cachedAudioTracksJson = "[]";
    std::string cachedSubtitleTracksJson = "[]";
    std::atomic_bool audioTracksDirty = true;
    std::atomic_bool subtitleTracksDirty = true;
    std::atomic_bool subtitleOverrideDirty = true;
    std::atomic_bool trackCacheEnabled = false;
    std::atomic_bool syncControlsPosted = false;
    std::atomic_bool syncPlaybackStatePending = false;

    // Layout change-gate cache (UI thread only). -1/empty = nothing applied.
    LONG lastLayoutWidth = -1;
    LONG lastLayoutHeight = -1;
    HWND lastLayoutHost = nullptr;
    HWND lastLayoutContainer = nullptr;
    RECT lastHostLayoutRect = {};
    bool lastHostLayoutRectValid = false;
    RECT lastWebBounds = {};
    bool lastWebBoundsValid = false;
    bool lastAppliedWebVisible = true;
    int timerTickCount = 0;

    // Chrome-hidden WebView hiding. Eligibility is parsed from the
    // playerControls JSON on the caller's thread into atomics; the actual
    // put_IsVisible transitions and hook install/uninstall happen on the
    // UI thread (webViewHidden and friends below are UI-thread only).
    std::atomic_bool chromeHideEligible = false;
    std::atomic<long long> overlayNeededUntilMs = 0;
    std::atomic<long long> lastNotificationToken = 0;
    bool webViewHidden = false;
    long long hideEligibleSinceMs = 0;
    long long suppressHideUntilMs = 0;
    bool hideDeferredForPlayback = false;
    HHOOK revealMouseHook = nullptr;
    HHOOK revealKeyboardHook = nullptr;
    std::atomic_bool revealMessagePosted = false;
    std::atomic<DWORD> pendingHiddenKeyVk = 0;
    bool awaitingHiddenKeyUp = false;
    DWORD hiddenKeyDownVk = 0;
    long long hiddenKeyDownAtMs = 0;
    std::string lastSyncControlsScript;

    friend LRESULT CALLBACK messageWindowProc(HWND hwnd, UINT message, WPARAM wParam, LPARAM lParam);
    friend LRESULT CALLBACK containerWindowProc(HWND hwnd, UINT message, WPARAM wParam, LPARAM lParam);
    friend LRESULT CALLBACK revealMouseHookProc(int code, WPARAM wParam, LPARAM lParam);
    friend LRESULT CALLBACK revealKeyboardHookProc(int code, WPARAM wParam, LPARAM lParam);

    void runNativeUiThread(
        std::string sourceUrl,
        std::vector<std::string> headerLines,
        bool playWhenReady,
        long long initialPositionMs,
        std::string controlsUrl,
        int decoderPriority,
        bool nvidiaRtxSuperResolutionEnabled,
        bool nvidiaRtxHdrEnabled,
        std::shared_ptr<InitializationState> initState
    ) {
        std::string failure;
        try {
            initializeOnNativeUiThread(sourceUrl, headerLines, playWhenReady, initialPositionMs, controlsUrl, decoderPriority, nvidiaRtxSuperResolutionEnabled, nvidiaRtxHdrEnabled);
        } catch (const std::exception &error) {
            failure = error.what();
            cleanupUiResources();
        }

        {
            std::lock_guard<std::mutex> lock(initState->mutex);
            initState->failure = failure;
            initState->complete = true;
        }
        initState->cv.notify_one();

        if (!failure.empty()) {
            return;
        }

        MSG msg = {};
        while (GetMessageW(&msg, nullptr, 0, 0) > 0) {
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
    }

    void initializeOnNativeUiThread(
        const std::string &sourceUrl,
        const std::vector<std::string> &headerLines,
        bool playWhenReady,
        long long initialPositionMs,
        const std::string &controlsUrl,
        int decoderPriority,
        bool nvidiaRtxSuperResolutionEnabled,
        bool nvidiaRtxHdrEnabled
    ) {
        registerWindowClasses();
        uiThreadId = GetCurrentThreadId();
        HRESULT oleResult = OleInitialize(nullptr);
        didOleInitialize = SUCCEEDED(oleResult);
        if (FAILED(oleResult)) {
            throw std::runtime_error(hresultMessage("OleInitialize", oleResult));
        }

        messageHwnd = CreateWindowExW(
            0,
            kMessageWindowClass,
            L"",
            0,
            0,
            0,
            0,
            0,
            HWND_MESSAGE,
            nullptr,
            gModule,
            this
        );
        if (!messageHwnd) {
            throw std::runtime_error("Unable to create Windows player message window.");
        }

        RECT bounds = {};
        GetClientRect(hostHwnd, &bounds);
        LONG width = std::max<LONG>(1, bounds.right - bounds.left);
        LONG height = std::max<LONG>(1, bounds.bottom - bounds.top);

        containerHwnd = CreateWindowExW(
            0,
            kContainerWindowClass,
            L"",
            WS_CHILD | WS_VISIBLE | WS_CLIPSIBLINGS,
            0,
            0,
            width,
            height,
            hostHwnd,
            nullptr,
            gModule,
            this
        );
        if (!containerHwnd) {
            throw std::runtime_error("Unable to create native player container window.");
        }

        startWebView(controlsUrl);
        startMpv(sourceUrl, headerLines, playWhenReady, initialPositionMs, decoderPriority, nvidiaRtxSuperResolutionEnabled, nvidiaRtxHdrEnabled);
        layoutNativeSubviews();
        if (!SetTimer(messageHwnd, NUVIO_TIMER_ID, 500, nullptr)) {
            throw std::runtime_error("Unable to start native player timer.");
        }
    }

    void cleanupUiResources() {
        uninstallRevealHooks();
        webViewHidden = false;
        if (messageHwnd) {
            KillTimer(messageHwnd, NUVIO_TIMER_ID);
        }
        if (webView && messageToken.value != 0) {
            webView->remove_WebMessageReceived(messageToken);
            messageToken.value = 0;
        }
        if (controller && acceleratorToken.value != 0) {
            controller->remove_AcceleratorKeyPressed(acceleratorToken);
            acceleratorToken.value = 0;
        }
        if (controller) {
            controller->Close();
            controller.Reset();
        }
        webView.Reset();
        environment.Reset();
        if (containerHwnd) {
            DestroyWindow(containerHwnd);
            containerHwnd = nullptr;
        }
        if (messageHwnd) {
            HWND hwnd = messageHwnd;
            messageHwnd = nullptr;
            DestroyWindow(hwnd);
        }
        if (didOleInitialize) {
            OleUninitialize();
            didOleInitialize = false;
        }
    }

    void postUiTask(std::function<void()> task) {
        if (shuttingDown.load()) return;
        {
            std::lock_guard<std::mutex> lock(uiTaskMutex);
            uiTasks.push_back(std::move(task));
        }
        HWND target = messageHwnd;
        if (target) {
            PostMessageW(target, WM_NUVIO_TASK, 0, 0);
        }
    }

    void sendUiTask(std::function<void()> task) {
        if (GetCurrentThreadId() == uiThreadId || !messageHwnd) {
            task();
            return;
        }

        auto done = std::make_shared<bool>(false);
        auto doneMutex = std::make_shared<std::mutex>();
        auto doneCv = std::make_shared<std::condition_variable>();
        {
            std::lock_guard<std::mutex> lock(uiTaskMutex);
            uiTasks.push_back([task = std::move(task), done, doneMutex, doneCv]() mutable {
                task();
                {
                    std::lock_guard<std::mutex> doneLock(*doneMutex);
                    *done = true;
                }
                doneCv->notify_one();
            });
        }
        // Both of these were unbounded, so a UI thread that had stopped pumping (already quit, or
        // stuck inside WebView2 teardown) blocked the caller forever. During shutdown that left the
        // player's windows alive on top of the AWT host, swallowing all input while video kept
        // playing. Bound both: a stalled UI thread now costs a short delay, not a permanent hang.
        DWORD_PTR sendResult = 0;
        SendMessageTimeoutW(
            messageHwnd, WM_NUVIO_TASK, 0, 0,
            SMTO_ABORTIFHUNG | SMTO_NORMAL, kUiTaskTimeoutMs, &sendResult
        );

        std::unique_lock<std::mutex> waitLock(*doneMutex);
        doneCv->wait_for(waitLock, std::chrono::milliseconds(kUiTaskTimeoutMs), [&]() { return *done; });
    }

    void startWebView(const std::string &controlsUrl) {
        std::wstring userDataDir = webViewUserDataDirectory();
        auto weakSelf = weak_from_this();
        HRESULT result = CreateCoreWebView2EnvironmentWithOptions(
            nullptr,
            userDataDir.c_str(),
            nullptr,
            Callback<ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler>(
                [weakSelf, controlsUrl](HRESULT envResult, ICoreWebView2Environment *createdEnvironment) -> HRESULT {
                    auto self = weakSelf.lock();
                    if (!self || self->shuttingDown.load()) return S_OK;
                    if (FAILED(envResult) || !createdEnvironment) {
                        return S_OK;
                    }
                    self->environment = createdEnvironment;
                    auto controllerWeakSelf = weakSelf;
                    HRESULT controllerResult = createdEnvironment->CreateCoreWebView2Controller(
                        self->containerHwnd,
                        Callback<ICoreWebView2CreateCoreWebView2ControllerCompletedHandler>(
                            [controllerWeakSelf, controlsUrl](HRESULT controllerResult, ICoreWebView2Controller *createdController) -> HRESULT {
                                auto controllerSelf = controllerWeakSelf.lock();
                                if (!controllerSelf || controllerSelf->shuttingDown.load()) return S_OK;
                                if (FAILED(controllerResult) || !createdController) {
                                    return S_OK;
                                }
                                controllerSelf->controller = createdController;
                                // Fresh controller: default-visible with no
                                // bounds, whatever the layout cache says.
                                controllerSelf->invalidateLayoutCache();
                                createdController->get_CoreWebView2(&controllerSelf->webView);

                                ComPtr<ICoreWebView2Controller2> controller2;
                                if (SUCCEEDED(createdController->QueryInterface(IID_PPV_ARGS(&controller2))) && controller2) {
                                    COREWEBVIEW2_COLOR transparent = {0, 0, 0, 0};
                                    controller2->put_DefaultBackgroundColor(transparent);
                                }

                                ComPtr<ICoreWebView2Settings> settings;
                                if (controllerSelf->webView && SUCCEEDED(controllerSelf->webView->get_Settings(&settings)) && settings) {
                                    settings->put_AreDefaultContextMenusEnabled(FALSE);
                                    settings->put_IsStatusBarEnabled(FALSE);
                                }

                                if (controllerSelf->webView) {
                                    auto acceleratorWeakSelf = controllerWeakSelf;
                                    controllerSelf->controller->add_AcceleratorKeyPressed(
                                        Callback<ICoreWebView2AcceleratorKeyPressedEventHandler>(
                                            [acceleratorWeakSelf](ICoreWebView2Controller *, ICoreWebView2AcceleratorKeyPressedEventArgs *args) -> HRESULT {
                                                auto acceleratorSelf = acceleratorWeakSelf.lock();
                                                if (!acceleratorSelf || acceleratorSelf->shuttingDown.load() || !args) return S_OK;

                                                COREWEBVIEW2_KEY_EVENT_KIND keyEventKind = COREWEBVIEW2_KEY_EVENT_KIND_KEY_DOWN;
                                                UINT virtualKey = 0;
                                                args->get_KeyEventKind(&keyEventKind);
                                                args->get_VirtualKey(&virtualKey);
                                                if (
                                                    virtualKey == VK_F11 &&
                                                    (
                                                        keyEventKind == COREWEBVIEW2_KEY_EVENT_KIND_KEY_DOWN ||
                                                        keyEventKind == COREWEBVIEW2_KEY_EVENT_KIND_SYSTEM_KEY_DOWN
                                                    )
                                                ) {
                                                    args->put_Handled(TRUE);
                                                    acceleratorSelf->sendPlayerEvent("toggleFullscreen", 0.0);
                                                }
                                                return S_OK;
                                            }
                                        ).Get(),
                                        &controllerSelf->acceleratorToken
                                    );

                                    auto messageWeakSelf = controllerWeakSelf;
                                    controllerSelf->webView->add_WebMessageReceived(
                                        Callback<ICoreWebView2WebMessageReceivedEventHandler>(
                                            [messageWeakSelf](ICoreWebView2 *, ICoreWebView2WebMessageReceivedEventArgs *args) -> HRESULT {
                                                auto messageSelf = messageWeakSelf.lock();
                                                if (!messageSelf || messageSelf->shuttingDown.load() || !args) return S_OK;
                                                PWSTR messageJson = nullptr;
                                                if (SUCCEEDED(args->get_WebMessageAsJson(&messageJson)) && messageJson) {
                                                    messageSelf->handleWebMessage(std::wstring(messageJson));
                                                    CoTaskMemFree(messageJson);
                                                }
                                                return S_OK;
                                            }
                                        ).Get(),
                                        &controllerSelf->messageToken
                                    );
                                    controllerSelf->layoutNativeSubviews();
                                    std::wstring url = toWide(controlsUrl);
                                    controllerSelf->webView->Navigate(url.c_str());
                                    createdController->MoveFocus(COREWEBVIEW2_MOVE_FOCUS_REASON_PROGRAMMATIC);
                                }
                                return S_OK;
                            }
                        ).Get()
                    );
                    (void)controllerResult;
                    return S_OK;
                }
            ).Get()
        );
        if (FAILED(result)) {
            throw std::runtime_error(hresultMessage("CreateCoreWebView2EnvironmentWithOptions", result));
        }
    }

    void startMpv(
        const std::string &sourceUrl,
        const std::vector<std::string> &headerLines,
        bool playWhenReady,
        long long initialPositionMs,
        int decoderPriority,
        bool nvidiaRtxSuperResolutionEnabled,
        bool nvidiaRtxHdrEnabled
    ) {
        MpvApi &api = mpvApi();
        // Gate RTX here, at the last mile, regardless of how the preference
        // got set (stored, synced from another device, toggled before a GPU
        // change): no NVIDIA adapter -> no adapter pin / d3d11vpp filter, and
        // software decoding (decoderPriority 2, hwdec=no below) cannot feed
        // d3d11vpp, which needs D3D11VA frames. Performance mode is gated in
        // PlayerEngine.desktop.kt before these flags reach the bridge.
        const bool rtxAllowed = (nvidiaRtxSuperResolutionEnabled || nvidiaRtxHdrEnabled) &&
            decoderPriority != 2 && hasNvidiaAdapter();
        const bool rtxSuperResolutionEnabled = nvidiaRtxSuperResolutionEnabled && rtxAllowed;
        const bool rtxHdrEnabled = nvidiaRtxHdrEnabled && rtxAllowed;
        bool rtxVideoEnabled = rtxSuperResolutionEnabled || rtxHdrEnabled;
        bool fastProfile = !rtxVideoEnabled && unifiedMemoryGpu();
        {
            std::lock_guard<std::mutex> lock(mpvMutex);
            // libmpv requires LC_NUMERIC=C: non-"C" locales that use comma
            // decimals make mpv_create fail. The JVM formats numbers through
            // java.util.Locale, so this C-level change does not affect Java.
            if (setlocale(LC_NUMERIC, "C") == nullptr) {
                throw std::runtime_error("setlocale(LC_NUMERIC, \"C\") failed.");
            }
            mpv = api.create();
            if (!mpv) {
                throw std::runtime_error("mpv_create failed.");
            }
            initialStartSeconds = initialPositionMs > 0 ? (double)initialPositionMs / 1000.0 : 0.0;

            // Warn floor normally: info lines otherwise cross JNI (two jstrings +
            // a callback each) only to be dropped by the Kotlin diagnostic
            // filter. NUVIO_DEBUG=1 / NUVIO_BRIDGE_DEBUG raise to info; the
            // in-app capture toggle raises a live player via setLogLevel.
            (void)api.requestLogMessages(mpv, mpvLogLevelFromEnv());
            setMpvOptionStringLocked("config", "no");
            setMpvOptionStringLocked("osc", "no");
            setMpvOptionStringLocked("input-default-bindings", "yes");
            setMpvOptionStringLocked("input-vo-keyboard", "no");
            setMpvOptionStringLocked("keep-open", "yes");
            setMpvOptionStringLocked("sub-ass-override", "no");
            setMpvOptionStringLocked("stop-playback-on-init-failure", "no");
            setMpvOptionStringLocked("volume-max", "200");
            setMpvOptionStringLocked("vo", "gpu-next,gpu,");
            if (rtxVideoEnabled) {
                setMpvOptionStringLocked("gpu-api", "d3d11");
                setMpvOptionStringLocked("hwdec", "d3d11va");
                setMpvOptionStringLocked("d3d11-adapter", "NVIDIA");
            } else if (fastProfile) {
                // Unified-memory GPU (Intel UHD 615 on the Surface Go 2, AMD
                // APUs): pin the zero-copy D3D11 path like the NVIDIA branch
                // instead of hwdec=auto, which can negotiate a copy-back
                // variant the iGPU cannot afford at 1080p+. No adapter pin:
                // the default adapter is the unified GPU that was detected.
                // decoderPriority==2 below still overrides hwdec to "no".
                setMpvOptionStringLocked("gpu-api", "d3d11");
                setMpvOptionStringLocked("hwdec", "d3d11va");
            } else {
                setMpvOptionStringLocked("gpu-api", "auto");
                setMpvOptionStringLocked("hwdec", "auto");
            }
            setMpvOptionStringLocked("hwdec-codecs", "all");

            rtxSuperResolution = rtxSuperResolutionEnabled;
            rtxHdr = rtxHdrEnabled;
            appliedVideoFilter = rtxVideoFilter(false);
            if (!appliedVideoFilter.empty()) {
                setMpvOptionStringLocked("vf", appliedVideoFilter.c_str());
            }
            setMpvOptionStringLocked("target-colorspace-hint", "yes");
            if (decoderPriority == 0) {
                setMpvOptionStringLocked("vd-lavc-software-fallback", "no");
            } else if (decoderPriority == 2) {
                setMpvOptionStringLocked("hwdec", "no");
                setMpvOptionStringLocked("vd-lavc-software-fallback", "yes");
            } else {
                setMpvOptionStringLocked("vd-lavc-software-fallback", "yes");
            }
            // Software-fallback decode (AV1 / profiles the iGPU cannot
            // decode): 4 threads starve the UI on a 2-core/4-thread Go 2.
            setMpvOptionStringLocked("vd-lavc-threads", lowEndDevice() ? "2" : "4");
            setMpvOptionStringLocked("tone-mapping", "bt.2390");
            setMpvOptionStringLocked("dither-depth", "auto");
            if (fastProfile) {
                setMpvOptionStringLocked("profile", "fast");
            } else {
                setMpvOptionStringLocked("deband", "yes");
                setMpvOptionStringLocked("scale", "spline36");
                setMpvOptionStringLocked("cscale", "spline36");
            }
            // 150+50 MiB of native demuxer cache is desktop-sized; on a
            // 4-8 GB low-end machine (performance-mode Auto) 64+16 MiB still
            // buffers minutes of typical streams without pressuring RAM
            // alongside the JVM heap and WebView2.
            if (lowEndDevice()) {
                setMpvOptionStringLocked("demuxer-max-bytes", "64MiB");
                setMpvOptionStringLocked("demuxer-max-back-bytes", "16MiB");
            } else {
                setMpvOptionStringLocked("demuxer-max-bytes", "150MiB");
                setMpvOptionStringLocked("demuxer-max-back-bytes", "50MiB");
            }
            setMpvOptionStringLocked("demuxer-seekable-cache", "yes");
            setMpvOptionStringLocked(
                "stream-lavf-o",
                "reconnect=1,reconnect_on_network_error=1,reconnect_on_http_error=%23%408,429,500,502,503,504,reconnect_delay_max=15"
            );
            std::string shaderCacheDirectory = mpvShaderCacheDirectory();
            if (!shaderCacheDirectory.empty()) {
                setMpvOptionStringLocked("gpu-shader-cache-dir", shaderCacheDirectory.c_str());
            }

            int64_t wid = (int64_t)(intptr_t)containerHwnd;
            int widResult = api.setOption(mpv, "wid", MPV_FORMAT_INT64, &wid);
            if (widResult < 0) {
                throw std::runtime_error(std::string("mpv wid option failed: ") + api.errorText(widResult));
            }

            {
                std::string headers;
                bool firstHeader = true;
                for (size_t index = 0; index < headerLines.size(); index++) {
                    if (!isSafePlaybackHeaderLine(headerLines[index])) continue;
                    if (!firstHeader) headers.push_back(',');
                    firstHeader = false;
                    // Escape backslashes and commas in header values
                    for (char c : headerLines[index]) {
                        if (c == '\\' || c == ',') headers.push_back('\\');
                        headers.push_back(c);
                    }
                }
                if (!headers.empty()) {
                    setMpvOptionStringLocked("http-header-fields", headers.c_str());
                }
            }
            if (!lavfOptions.empty()) {
                setMpvOptionStringLocked("demuxer-lavf-o", lavfOptions.c_str());
            }

            int initResult = api.initialize(mpv);
            if (initResult < 0) {
                throw std::runtime_error(std::string("mpv_initialize failed: ") + api.errorText(initResult));
            }

            // Event-driven state, Stremio shell-ng style: track-list and
            // playback-state changes push a coalesced controls sync instead
            // of the timer re-reading/rebuilding everything at 2 Hz.
            // FORMAT_NONE = change notification only; syncControls reads the
            // values it needs when it actually runs. Registered before
            // loadfile so the initial track-list is observed too.
            if (api.observeProperty) {
                api.observeProperty(mpv, kObserveTrackList, "track-list", MPV_FORMAT_NONE);
                api.observeProperty(mpv, kObserveAudioTrackId, "aid", MPV_FORMAT_NONE);
                api.observeProperty(mpv, kObserveSubtitleTrackId, "sid", MPV_FORMAT_NONE);
                api.observeProperty(mpv, kObserveSubtitleCodec, "current-tracks/sub/codec", MPV_FORMAT_NONE);
                api.observeProperty(mpv, kObservePause, "pause", MPV_FORMAT_NONE);
                api.observeProperty(mpv, kObservePausedForCache, "paused-for-cache", MPV_FORMAT_NONE);
                api.observeProperty(mpv, kObserveEofReached, "eof-reached", MPV_FORMAT_NONE);
                api.observeProperty(mpv, kObserveCoreIdle, "core-idle", MPV_FORMAT_NONE);
                api.observeProperty(mpv, kObserveVolume, "volume", MPV_FORMAT_NONE);
                api.observeProperty(mpv, kObserveDuration, "duration", MPV_FORMAT_NONE);
                trackCacheEnabled.store(true);
            }

            audioErrorSeen = false;
            if (!isAllowedPlaybackSource(sourceUrl)) {
                throw std::runtime_error("blocked playback source scheme");
            }
            std::vector<const char *> loadCommand = {"loadfile", sourceUrl.c_str()};
            std::string loadOptions;
            if (initialPositionMs > 0 || initialProgressFraction > 0) {
                char startBuffer[64];
                if (initialPositionMs > 0) {
                    std::snprintf(startBuffer, sizeof(startBuffer), "start=%.3f", (double)initialPositionMs / 1000.0);
                } else {
                    std::snprintf(startBuffer, sizeof(startBuffer), "start=%.4f%%", initialProgressFraction * 100.0);
                }
                loadOptions = startBuffer;
                loadCommand.push_back("replace");
                loadCommand.push_back("-1");
                loadCommand.push_back(loadOptions.c_str());
            }
            loadCommand.push_back(nullptr);

            int commandResult = api.command(mpv, loadCommand.data());
            if (commandResult < 0) {
                throw std::runtime_error(std::string("mpv loadfile failed: ") + api.errorText(commandResult));
            }
        }

        setPaused(!playWhenReady);
        auto self = shared_from_this();
        eventThread = std::thread([self]() { self->drainMpvEvents(); });
    }

    void invalidateLayoutCache() {
        lastLayoutWidth = -1;
        lastLayoutHeight = -1;
        lastLayoutHost = nullptr;
        lastLayoutContainer = nullptr;
        lastHostLayoutRectValid = false;
        lastWebBoundsValid = false;
        lastAppliedWebVisible = true;
    }

    // Change-gated layout. Real resizes already arrive via WM_SIZE, PiP
    // onResized and reparentSurface; the 500 ms timer calling this is only
    // a safety net, so identical geometry must cost two rect reads and no
    // SetWindowPos / put_Bounds / put_IsVisible at all — each of those
    // invalidates the transparent WebView2 surface DWM blends over the
    // video. force=true re-applies everything (reparent); forceZOrder
    // re-asserts container z-order + WebView visibility only (5 s safety
    // tick), without touching bounds.
    void layoutNativeSubviews(bool force = false, bool forceZOrder = false) {
        if (shuttingDown.load() || !hostHwnd || !IsWindow(hostHwnd)) {
            return;
        }
        RECT bounds = {};
        HWND rootWindow = GetAncestor(hostHwnd, GA_ROOT);
        const bool pipHost = rootWindow && IsWindow(rootWindow) && GetPropW(rootWindow, L"NuvioPipOldProc");
        if (pipHost) {
            GetClientRect(rootWindow, &bounds);
            LONG rw = std::max<LONG>(1, bounds.right - bounds.left);
            LONG rh = std::max<LONG>(1, bounds.bottom - bounds.top);
            RECT hostRect = {0, 0, rw, rh};
            if (force || !lastHostLayoutRectValid || hostHwnd != lastLayoutHost ||
                hostRect.right != lastHostLayoutRect.right || hostRect.bottom != lastHostLayoutRect.bottom) {
                SetWindowPos(hostHwnd, nullptr, 0, 0, rw, rh, SWP_NOZORDER | SWP_NOACTIVATE | SWP_NOCOPYBITS);
                lastHostLayoutRect = hostRect;
                lastHostLayoutRectValid = true;
            }
        } else {
            GetClientRect(hostHwnd, &bounds);
            lastHostLayoutRectValid = false;
        }
        LONG width = std::max<LONG>(1, bounds.right - bounds.left);
        LONG height = std::max<LONG>(1, bounds.bottom - bounds.top);
        const bool geometryChanged = width != lastLayoutWidth || height != lastLayoutHeight ||
            hostHwnd != lastLayoutHost || containerHwnd != lastLayoutContainer;
        if (containerHwnd && (force || forceZOrder || geometryChanged)) {
            SetWindowPos(containerHwnd, HWND_TOP, 0, 0, width, height, SWP_SHOWWINDOW | SWP_NOACTIVATE | SWP_NOCOPYBITS);
        }
        if (controller) {
            RECT webBounds = {0, 0, width, height};
            if (force || !lastWebBoundsValid ||
                webBounds.right != lastWebBounds.right || webBounds.bottom != lastWebBounds.bottom) {
                controller->put_Bounds(webBounds);
                lastWebBounds = webBounds;
                lastWebBoundsValid = true;
            }
            const bool desiredVisible = !webViewHidden;
            if (force || desiredVisible != lastAppliedWebVisible) {
                controller->put_IsVisible(desiredVisible ? TRUE : FALSE);
                lastAppliedWebVisible = desiredVisible;
            }
        }
        lastLayoutWidth = width;
        lastLayoutHeight = height;
        lastLayoutHost = hostHwnd;
        lastLayoutContainer = containerHwnd;
    }

    // ---- Chrome-hidden WebView hiding -------------------------------------
    // While the chrome is auto-hidden and nothing else needs the overlay
    // (no skip/next-episode/recommendation prompt, parental guide, opening
    // overlay, error, toast, party pill, lock, PiP), the full-window
    // transparent WebView2 is put_IsVisible(FALSE) so DWM stops alpha-
    // blending it over every video frame on the iGPU. Eligibility comes
    // from the playerControls JSON Kotlin already sends; playback state is
    // double-checked against mpv before hiding, and pause/buffering/EOF
    // property events reveal it again even if Kotlin state lags.
    void updateChromeHideEligibility(const std::string &json) {
        const bool skipPrompt = jsonBoolField(json, "skipPromptVisible", false) &&
            !jsonBoolField(json, "skipPromptDismissed", false);
        const bool recommendations = jsonBoolField(json, "movieRecommendationsVisible", false) &&
            jsonLongField(json, "movieRecommendationStage", 0) > 0 &&
            !jsonBoolField(json, "movieRecommendationsDismissed", false);
        bool partyActive = false;
        size_t partyIndex = json.find("\"party\":");
        if (partyIndex != std::string::npos) {
            partyActive = json.find("\"active\":true", partyIndex) != std::string::npos;
        }
        const bool eligible =
            !jsonBoolField(json, "controlsVisible", true) &&
            jsonBoolField(json, "isPlaying", false) &&
            !jsonBoolField(json, "isLoading", false) &&
            !jsonBoolField(json, "showOpeningOverlay", false) &&
            !jsonBoolField(json, "showParentalGuide", false) &&
            !jsonBoolField(json, "showP2pConsent", false) &&
            !jsonBoolField(json, "isInPip", false) &&
            !jsonBoolField(json, "isLocked", false) &&
            !jsonBoolField(json, "lockedOverlayVisible", false) &&
            !skipPrompt &&
            !jsonBoolField(json, "nextEpisodeVisible", false) &&
            !recommendations &&
            !partyActive &&
            jsonStringFieldEmpty(json, "playbackErrorMessage");
        chromeHideEligible.store(eligible);

        // Toasts are JS-timed (1.4 s) and the message stays in state after
        // expiry, so key overlay-needed off the token change, not the text.
        const long long token = jsonLongField(json, "notificationToken", 0);
        if (token != lastNotificationToken.exchange(token) &&
            !jsonStringFieldEmpty(json, "notificationMessage")) {
            overlayNeededUntilMs.store(steadyNowMs() + 2000);
        }
    }

    void applyChromeHideEligibility() {
        if (shuttingDown.load()) return;
        if (!chromeHideEligible.load()) {
            hideEligibleSinceMs = 0;
            hideDeferredForPlayback = false;
            if (webViewHidden) {
                showWebViewIfHidden();
                syncControls(true);
            }
            return;
        }
        if (hideEligibleSinceMs == 0) {
            hideEligibleSinceMs = steadyNowMs();
        }
    }

    void maybeHideWebView() {
        if (webViewHidden || !controller || !controlsWebReady.load()) return;
        if (!chromeHideEligible.load() || hideDeferredForPlayback) return;
        const long long now = steadyNowMs();
        if (now < overlayNeededUntilMs.load() || now < suppressHideUntilMs) return;
        if (hideEligibleSinceMs == 0) {
            hideEligibleSinceMs = now;
            return;
        }
        // Let the 160 ms CSS chrome fade finish before the surface goes.
        if (now - hideEligibleSinceMs < 300) return;
        // Kotlin state can lag mpv: never hide over a pause/buffer/EOF
        // overlay. Deferred until the next playback property event or
        // eligibility change, so this is not a per-tick mpv read.
        if (isPaused() || flagProperty("paused-for-cache", false) || isEnded()) {
            hideDeferredForPlayback = true;
            return;
        }
        webViewHidden = true;
        controller->put_IsVisible(FALSE);
        lastAppliedWebVisible = false;
        lastSyncControlsScript.clear();
        installRevealHooks();
        if (containerHwnd && IsWindow(containerHwnd)) {
            SetFocus(containerHwnd);
        }
    }

    void showWebViewIfHidden() {
        if (!webViewHidden) return;
        webViewHidden = false;
        hideEligibleSinceMs = 0;
        if (controller) {
            controller->put_IsVisible(TRUE);
            lastAppliedWebVisible = true;
            controller->MoveFocus(COREWEBVIEW2_MOVE_FOCUS_REASON_PROGRAMMATIC);
        }
        if (!awaitingHiddenKeyUp) {
            uninstallRevealHooks();
        }
    }

    void installRevealHooks() {
        if (revealMouseHook && revealKeyboardHook) return;
        gRevealHookPlayer.store(this);
        if (!revealMouseHook) {
            revealMouseHook = SetWindowsHookExW(WH_MOUSE_LL, revealMouseHookProc, gModule, 0);
        }
        if (!revealKeyboardHook) {
            revealKeyboardHook = SetWindowsHookExW(WH_KEYBOARD_LL, revealKeyboardHookProc, gModule, 0);
        }
        // If hook installation failed the WebView stays hidden until the
        // next Kotlin state change; do not strand the user without chrome.
        if (!revealMouseHook && !revealKeyboardHook) {
            gRevealHookPlayer.store(nullptr);
            webViewHidden = false;
            if (controller) {
                controller->put_IsVisible(TRUE);
                lastAppliedWebVisible = true;
            }
            hideDeferredForPlayback = true;
        }
    }

    void uninstallRevealHooks() {
        if (revealMouseHook) {
            UnhookWindowsHookEx(revealMouseHook);
            revealMouseHook = nullptr;
        }
        if (revealKeyboardHook) {
            UnhookWindowsHookEx(revealKeyboardHook);
            revealKeyboardHook = nullptr;
        }
        WindowsMpvWebPlayer *expected = this;
        gRevealHookPlayer.compare_exchange_strong(expected, nullptr);
        awaitingHiddenKeyUp = false;
        hiddenKeyDownVk = 0;
    }

    bool isForegroundPlayerWindow() {
        if (!containerHwnd || !IsWindow(containerHwnd)) return false;
        HWND foreground = GetForegroundWindow();
        if (!foreground) return false;
        HWND root = GetAncestor(containerHwnd, GA_ROOT);
        return root && GetAncestor(foreground, GA_ROOT) == root;
    }

    // Called from the hook procs (UI thread). Cheap checks only; the real
    // reveal is posted to the message window.
    void noteHiddenInputActivity(WPARAM kind, DWORD virtualKey, const POINT *point) {
        if (shuttingDown.load()) return;
        if (revealMessagePosted.load()) {
            // A key landing in the same instant as a mouse reveal must not
            // be dropped; the reveal handler replays it after showing.
            if (kind == 1) pendingHiddenKeyVk.store(virtualKey);
            return;
        }
        // Hooks can briefly outlive the hidden state while awaiting the
        // revealing key's key-up; ignore everything else in that window.
        if (kind == 2) {
            if (!awaitingHiddenKeyUp || virtualKey != hiddenKeyDownVk) return;
        } else if (!webViewHidden) {
            return;
        }
        if (!isForegroundPlayerWindow()) return;
        if (kind == 0 && point) {
            RECT rect = {};
            if (!GetWindowRect(containerHwnd, &rect) || !PtInRect(&rect, *point)) return;
        }
        if (messageHwnd && !revealMessagePosted.exchange(true)) {
            PostMessageW(messageHwnd, WM_NUVIO_REVEAL, kind, (LPARAM)virtualKey);
        }
    }

    void revealFromHiddenInput(WPARAM kind, DWORD virtualKey) {
        revealMessagePosted.store(false);
        if (shuttingDown.load()) return;
        if (kind == 2) {
            // Key up for a key whose down revealed the chrome: forward it so
            // JS hold-to-speed etc. cannot stick, then drop the hooks.
            if (awaitingHiddenKeyUp && virtualKey == hiddenKeyDownVk) {
                dispatchSyntheticKey(virtualKey, false);
                uninstallRevealHooks();
            }
            return;
        }
        if (!webViewHidden) return;
        suppressHideUntilMs = steadyNowMs() + 1500;
        DWORD keyToDispatch = kind == 1 ? virtualKey : pendingHiddenKeyVk.exchange(0);
        const bool keyStillDown = keyToDispatch != 0 &&
            (GetAsyncKeyState((int)keyToDispatch) & 0x8000) != 0;
        if (keyStillDown) {
            awaitingHiddenKeyUp = true;
            hiddenKeyDownVk = keyToDispatch;
            hiddenKeyDownAtMs = steadyNowMs();
        }
        showWebViewIfHidden();
        sendPlayerEvent("cursorActivity", 0.0);
        syncControls(true);
        if (keyToDispatch != 0) {
            dispatchSyntheticKey(keyToDispatch, true);
            if (!keyStillDown) {
                // Released before the reveal ran (quick tap): replay the
                // key-up too, or JS hold-to-speed would stick on.
                dispatchSyntheticKey(keyToDispatch, false);
            }
        }
    }

    // The key that revealed the chrome never reached the hidden WebView;
    // replay it as a DOM KeyboardEvent so Space/arrows/shortcuts act on
    // first press exactly as they did with the overlay visible. controls.js
    // keys off event.code (plus shiftKey), both supplied here.
    void dispatchSyntheticKey(DWORD virtualKey, bool keyDown) {
        if (!webView || !controlsWebReady.load()) return;
        std::string key;
        std::string code;
        if (virtualKey >= 'A' && virtualKey <= 'Z') {
            code = std::string("Key") + (char)virtualKey;
            key = std::string(1, (char)std::tolower((int)virtualKey));
        } else if (virtualKey >= '0' && virtualKey <= '9') {
            code = std::string("Digit") + (char)virtualKey;
            key = std::string(1, (char)virtualKey);
        } else {
            switch (virtualKey) {
                case VK_SPACE: key = " "; code = "Space"; break;
                case VK_LEFT: key = "ArrowLeft"; code = "ArrowLeft"; break;
                case VK_RIGHT: key = "ArrowRight"; code = "ArrowRight"; break;
                case VK_UP: key = "ArrowUp"; code = "ArrowUp"; break;
                case VK_DOWN: key = "ArrowDown"; code = "ArrowDown"; break;
                case VK_ESCAPE: key = "Escape"; code = "Escape"; break;
                case VK_RETURN: key = "Enter"; code = "Enter"; break;
                case VK_TAB: key = "Tab"; code = "Tab"; break;
                case VK_BACK: key = "Backspace"; code = "Backspace"; break;
                case VK_DELETE: key = "Delete"; code = "Delete"; break;
                case VK_HOME: key = "Home"; code = "Home"; break;
                case VK_END: key = "End"; code = "End"; break;
                case VK_PRIOR: key = "PageUp"; code = "PageUp"; break;
                case VK_NEXT: key = "PageDown"; code = "PageDown"; break;
                // No VK_F11: the container window (focused while hidden)
                // already turns the real F11 into toggleFullscreen, and a
                // synthetic one would toggle straight back.
                case VK_F11: return;
                case VK_OEM_COMMA: key = ","; code = "Comma"; break;
                case VK_OEM_PERIOD: key = "."; code = "Period"; break;
                case VK_OEM_2: key = "/"; code = "Slash"; break;
                default: return;
            }
        }
        const bool shift = (GetKeyState(VK_SHIFT) & 0x8000) != 0;
        const bool ctrl = (GetKeyState(VK_CONTROL) & 0x8000) != 0;
        const bool alt = (GetKeyState(VK_MENU) & 0x8000) != 0;
        std::wstring script = L"document.dispatchEvent(new KeyboardEvent(";
        script += keyDown ? L"\"keydown\"" : L"\"keyup\"";
        script += L",{key:";
        script += javaScriptStringLiteral(key);
        script += L",code:";
        script += javaScriptStringLiteral(code);
        script += shift ? L",shiftKey:true" : L",shiftKey:false";
        script += ctrl ? L",ctrlKey:true" : L",ctrlKey:false";
        script += alt ? L",altKey:true" : L",altKey:false";
        script += L",bubbles:true,cancelable:true}));";
        webView->ExecuteScript(script.c_str(), nullptr);
    }

    void focusNativeControls() {
        if (containerHwnd && IsWindow(containerHwnd)) {
            SetFocus(containerHwnd);
        }
        if (controller) {
            controller->MoveFocus(COREWEBVIEW2_MOVE_FOCUS_REASON_PROGRAMMATIC);
        }
        if (webView && controlsWebReady.load()) {
            webView->ExecuteScript(
                L"(function(){var root=document.getElementById('playerRoot');"
                L"if(root){root.focus({preventScroll:true});}})()",
                nullptr
            );
        }
    }

    void flushPendingControlsJsonIfReady() {
        if (!webView || !controlsWebReady.load()) {
            return;
        }
        std::string controlsJson;
        {
            std::lock_guard<std::mutex> lock(controlsMutex);
            controlsJson = pendingControlsJson;
            pendingControlsJson.clear();
        }
        if (controlsJson.empty()) return;
        std::wstring script =
            L"(function(){if(!window.playerControls)return 'missing';window.playerControls(JSON.parse(" +
            javaScriptStringLiteral(controlsJson) +
            L"));return 'applied';})()";
        webView->ExecuteScript(script.c_str(), nullptr);
    }

    // Coalesced sync request from mpv's event thread (property changes).
    // Playback-state changes also re-check WebView visibility: pausing or
    // buffering while the chrome is hidden must surface the overlay even
    // before Kotlin's next controls state arrives.
    void postSyncControlsFromMpvEvent(bool playbackStateChanged) {
        if (playbackStateChanged) syncPlaybackStatePending.store(true);
        if (syncControlsPosted.exchange(true)) return;
        postUiTask([self = shared_from_this()]() {
            self->syncControlsPosted.store(false);
            const bool playbackStateChanged = self->syncPlaybackStatePending.exchange(false);
            if (self->shuttingDown.load()) return;
            if (playbackStateChanged) {
                self->hideDeferredForPlayback = false;
                if (self->webViewHidden &&
                    (self->isPaused() || self->flagProperty("paused-for-cache", false) || self->isEnded())) {
                    self->suppressHideUntilMs = steadyNowMs() + 1500;
                    self->showWebViewIfHidden();
                    self->syncControls(true);
                    return;
                }
            }
            self->syncControls();
        });
    }

    void syncControls(bool force = false) {
        if (!webView || webViewHidden || !controlsWebReady.load()) return;
        // Single pass: each mpv property is read once. The old version
        // re-read time-pos up to 3x and duration/pause twice through
        // bufferedPositionMs()/isLoading(), then rebuilt both track lists.
        const double duration = doubleProperty("duration", 0.0);
        const double rawPosition = doubleProperty("time-pos", 0.0);
        const double position = std::isfinite(rawPosition) ? std::max(rawPosition, 0.0) : 0.0;
        double bufferedAhead = 0.0;
        const double cacheTime = doubleProperty("demuxer-cache-time", 0.0);
        if (std::isfinite(cacheTime) && cacheTime > 0.0) {
            const double effectivePosition =
                (initialStartSeconds > 0.0 && position + 5.0 < initialStartSeconds)
                    ? initialStartSeconds
                    : position;
            bufferedAhead = cacheTime >= effectivePosition - 5.0
                ? std::max(cacheTime - effectivePosition, 0.0)
                : std::max(cacheTime - position, 0.0);
        } else {
            const double cacheDuration = doubleProperty("demuxer-cache-duration", 0.0);
            if (std::isfinite(cacheDuration) && cacheDuration > 0.0) {
                bufferedAhead = cacheDuration;
            }
        }
        const double bufferedPosition = position + bufferedAhead;
        const double volumeLevel = volume();
        const bool paused = isPaused();
        const bool pausedForCache = flagProperty("paused-for-cache", false);
        const bool eofReached = isEnded();
        const bool coreIdle = flagProperty("core-idle", true);
        const bool fileReady = duration > 0.0 || int64Property("track-list/count", 0) > 0;
        const bool loading = !fileReady || (coreIdle && !paused && !eofReached) || pausedForCache;
        // Subtitle ASS override only depends on the selected subtitle
        // track/codec; re-check it on track events, not every tick.
        if (subtitleOverrideDirty.exchange(false)) {
            syncSubtitleTrackOverride();
        }
        const std::string audioTracks = audioTracksJson();
        const std::string subtitleTracks = subtitleTracksJson();

        std::ostringstream script;
        script << "window.playerUpdate({duration:" << duration
               << ",position:" << position
               << ",bufferedPosition:" << bufferedPosition
               << ",volumeLevel:" << volumeLevel
               << ",paused:" << (paused ? "true" : "false")
               << ",loading:" << (loading ? "true" : "false")
               << ",audioTracks:" << audioTracks
               << ",subtitleTracks:" << subtitleTracks
               << "})";
        std::string scriptText = script.str();
        // Paused/idle: identical update 2x/sec used to be parsed and
        // signature-checked in JS for nothing. Track fields cannot be
        // omitted instead — normalizeTracks(undefined) clears the lists.
        if (!force && scriptText == lastSyncControlsScript) return;
        lastSyncControlsScript = scriptText;
        std::wstring wideScript = toWide(scriptText);
        webView->ExecuteScript(wideScript.c_str(), nullptr);
    }

    void handleWebMessage(const std::wstring &messageJson) {
        std::string type = extractJsonString(messageJson, L"type");
        if (type.empty()) return;
        double value = extractJsonNumber(messageJson, L"value", 0.0);

        if (type == "controlsReady") {
            controlsWebReady.store(true);
            flushPendingControlsJsonIfReady();
            syncControls(true);
            return;
        }
        if (type == "selectSubtitleTrack") {
            selectSubtitleTrackId((int)std::llround(value));
            syncControls(true);
            return;
        }
        if (type == "setPlaybackState" || type == "setPlaybackStateQuiet") {
            bool shouldPlay = value >= 0.5;
            if (shouldPlay && isEnded()) {
                seekToMilliseconds(0);
            }
            setPaused(!shouldPlay);
            sendPlayerEvent(type, value);
            return;
        }
        if (type == "dragWindow") {
            beginWindowDrag();
            return;
        }
        if (type == "resizeWindow") {
            int hitTest = (int)std::llround(value);
            if (hitTest >= 10 && hitTest <= 17) {
                beginWindowResize(hitTest);
            }
            return;
        }
        sendPlayerEvent(type, value);
    }

    static std::string extractJsonString(const std::wstring &json, const std::wstring &field) {
        std::wstring key = L"\"" + field + L"\"";
        size_t keyIndex = json.find(key);
        if (keyIndex == std::wstring::npos) return std::string();
        size_t colon = json.find(L':', keyIndex + key.size());
        if (colon == std::wstring::npos) return std::string();
        size_t quote = json.find(L'"', colon + 1);
        if (quote == std::wstring::npos) return std::string();

        std::wstring result;
        bool escaping = false;
        for (size_t index = quote + 1; index < json.size(); index++) {
            wchar_t ch = json[index];
            if (escaping) {
                switch (ch) {
                    case L'"': result.push_back(L'"'); break;
                    case L'\\': result.push_back(L'\\'); break;
                    case L'/': result.push_back(L'/'); break;
                    case L'b': result.push_back(L'\b'); break;
                    case L'f': result.push_back(L'\f'); break;
                    case L'n': result.push_back(L'\n'); break;
                    case L'r': result.push_back(L'\r'); break;
                    case L't': result.push_back(L'\t'); break;
                    default: result.push_back(ch); break;
                }
                escaping = false;
                continue;
            }
            if (ch == L'\\') {
                escaping = true;
                continue;
            }
            if (ch == L'"') break;
            result.push_back(ch);
        }
        return toUtf8(result);
    }

    static double extractJsonNumber(const std::wstring &json, const std::wstring &field, double fallback) {
        std::wstring key = L"\"" + field + L"\"";
        size_t keyIndex = json.find(key);
        if (keyIndex == std::wstring::npos) return fallback;
        size_t colon = json.find(L':', keyIndex + key.size());
        if (colon == std::wstring::npos) return fallback;
        size_t start = json.find_first_not_of(L" \t\r\n", colon + 1);
        if (start == std::wstring::npos) return fallback;
        size_t end = start;
        while (end < json.size()) {
            wchar_t ch = json[end];
            if (!(std::iswdigit(ch) || ch == L'-' || ch == L'+' || ch == L'.' || ch == L'e' || ch == L'E')) {
                break;
            }
            end++;
        }
        if (end <= start) return fallback;
        try {
            return std::stod(json.substr(start, end - start));
        } catch (...) {
            return fallback;
        }
    }

    std::string rtxVideoFilter(bool sourceIsSdr) const {
        const bool hdr = rtxHdr && sourceIsSdr;
        if (rtxSuperResolution && hdr) {
            return "d3d11vpp=scale=2:scaling-mode=nvidia:format=x2bgr10:nvidia-true-hdr,format=x2bgr10:transfer=pq:primaries=bt.2020";
        }
        if (rtxSuperResolution) {
            return "d3d11vpp=scale=2:scaling-mode=nvidia";
        }
        if (hdr) {
            return "d3d11vpp=format=x2bgr10:nvidia-true-hdr,format=x2bgr10:transfer=pq:primaries=bt.2020";
        }
        return "";
    }

    void updateRtxVideoFilter() {
        if (!rtxHdr) return;
        std::string gamma = stringProperty("video-params/gamma", "");
        if (gamma.empty()) return;
        const bool sourceIsSdr = gamma != "pq" && gamma != "hlg";
        std::string wanted = rtxVideoFilter(sourceIsSdr);
        if (wanted == appliedVideoFilter) return;
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return;
        mpvApi().setPropertyString(mpv, "vf", wanted.c_str());
        appliedVideoFilter = wanted;
    }

    void drainMpvEvents() {
        while (!stopping.load()) {
            mpv_handle *current = nullptr;
            {
                std::lock_guard<std::mutex> lock(mpvMutex);
                current = mpv;
            }
            if (!current) {
                return;
            }

            mpv_event *event = mpvApi().waitEvent(current, 0.5);
            if (!event) continue;
            if (event->event_id == MPV_EVENT_SHUTDOWN) {
                return;
            }
            if (event->event_id == MPV_EVENT_LOG_MESSAGE) {
                const auto *message = static_cast<const mpv_event_log_message *>(event->data);
                if (message) {
                    if (message->log_level <= MPV_LOG_LEVEL_ERROR && message->text) {
                        std::string prefix = message->prefix ? message->prefix : "";
                        std::string text = message->text;
                        std::transform(text.begin(), text.end(), text.begin(), [](unsigned char c) { return static_cast<char>(std::tolower(c)); });
                        if (prefix.rfind("ad", 0) == 0 || prefix.rfind("ao", 0) == 0 ||
                            text.find("audio decoder") != std::string::npos ||
                            text.find("audio output") != std::string::npos) {
                            audioErrorSeen = true;
                        }
                    }
                    sendPlayerLog(message->prefix, message->log_level, message->text);
                }
            }
            if (event->event_id == MPV_EVENT_PROPERTY_CHANGE) {
                switch (event->reply_userdata) {
                    case kObserveTrackList:
                    case kObserveAudioTrackId:
                    case kObserveSubtitleTrackId:
                    case kObserveSubtitleCodec:
                        invalidateTrackCache();
                        postSyncControlsFromMpvEvent(false);
                        break;
                    case kObservePause:
                    case kObservePausedForCache:
                    case kObserveEofReached:
                    case kObserveCoreIdle:
                        postSyncControlsFromMpvEvent(true);
                        break;
                    case kObserveVolume:
                    case kObserveDuration:
                        postSyncControlsFromMpvEvent(false);
                        break;
                    default:
                        break;
                }
            }
            if (event->event_id == MPV_EVENT_VIDEO_RECONFIG) {
                updateRtxVideoFilter();
            }
            if (event->event_id == MPV_EVENT_END_FILE) {
                const auto *end = static_cast<const mpv_event_end_file *>(event->data);
                if (end && end->reason == MPV_END_FILE_REASON_ERROR) {
                    sendPlayerEvent(audioErrorSeen ? "mpvEndFileAudioError" : "mpvEndFileError", end->error);
                }
            }
        }
    }

    JNIEnv *jniEnvDidAttach(bool *didAttach) {
        if (didAttach) *didAttach = false;
        if (!javaVm) return nullptr;
        JNIEnv *env = nullptr;
        jint status = javaVm->GetEnv((void **)&env, JNI_VERSION_1_6);
        if (status == JNI_OK) return env;
        if (status != JNI_EDETACHED) return nullptr;
        if (javaVm->AttachCurrentThread((void **)&env, nullptr) != JNI_OK) {
            return nullptr;
        }
        if (didAttach) *didAttach = true;
        return env;
    }

    void sendPlayerEvent(const std::string &type, double value) {
        if (!eventSink || !eventMethod) return;
        bool didAttach = false;
        JNIEnv *env = jniEnvDidAttach(&didAttach);
        if (!env) return;

        jstring eventType = newJavaStringUtf8(env, type);
        env->CallVoidMethod(eventSink, eventMethod, eventType, (jdouble)value);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
        }
        if (eventType) {
            env->DeleteLocalRef(eventType);
        }
        if (didAttach) {
            javaVm->DetachCurrentThread();
        }
    }

    void sendPlayerLog(const char *prefix, int level, const char *text) {
        if (!eventSink || !logMethod || !text) return;
        bool didAttach = false;
        JNIEnv *env = jniEnvDidAttach(&didAttach);
        if (!env) return;

        jstring prefixText = newJavaStringUtf8(env, prefix ? prefix : "");
        jstring messageText = newJavaStringUtf8(env, text);
        env->CallVoidMethod(eventSink, logMethod, prefixText, (jint)level, messageText);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
        }
        if (prefixText) env->DeleteLocalRef(prefixText);
        if (messageText) env->DeleteLocalRef(messageText);
        if (didAttach) {
            javaVm->DetachCurrentThread();
        }
    }

    void setMpvOptionStringLocked(const char *name, const char *value) {
        (void)mpvApi().setOptionString(mpv, name, value);
    }

    double doubleProperty(const char *name, double fallback) {
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return fallback;
        double value = fallback;
        int result = mpvApi().getProperty(mpv, name, MPV_FORMAT_DOUBLE, &value);
        if (result < 0) {
            return fallback;
        }
        return value;
    }

    long long int64Property(const char *name, long long fallback) {
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return fallback;
        int64_t value = fallback;
        int result = mpvApi().getProperty(mpv, name, MPV_FORMAT_INT64, &value);
        if (result < 0) {
            return fallback;
        }
        return value;
    }

    bool flagProperty(const char *name, bool fallback) {
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return fallback;
        int flag = fallback ? 1 : 0;
        int result = mpvApi().getProperty(mpv, name, MPV_FORMAT_FLAG, &flag);
        if (result < 0) {
            return fallback;
        }
        return flag != 0;
    }

    std::string stringProperty(const char *name, const std::string &fallback) {
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return fallback;
        char *value = nullptr;
        int propertyResult = mpvApi().getProperty(mpv, name, MPV_FORMAT_STRING, &value);
        if (propertyResult < 0 || !value) {
            return fallback;
        }
        std::string result(value);
        mpvApi().freeValue(value);
        return result;
    }

    bool setStringProperty(const char *name, const std::string &value) {
        if (!name || !*name) return false;
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return false;
        return mpvApi().setPropertyString(mpv, name, value.c_str()) >= 0;
    }

    void command(const std::vector<std::string> &args) {
        if (args.empty()) return;
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return;
        std::vector<const char *> cargs;
        cargs.reserve(args.size() + 1);
        for (const std::string &arg : args) {
            cargs.push_back(arg.c_str());
        }
        cargs.push_back(nullptr);
        mpvApi().command(mpv, cargs.data());
    }

    double rawPositionSeconds() {
        double position = doubleProperty("time-pos", 0.0);
        return std::isfinite(position) ? std::max(position, 0.0) : 0.0;
    }

    double effectiveCachePositionSeconds() {
        double position = rawPositionSeconds();
        if (initialStartSeconds > 0.0 && position + 5.0 < initialStartSeconds) {
            return initialStartSeconds;
        }
        return position;
    }

    double cacheAheadSeconds() {
        double effectivePosition = effectiveCachePositionSeconds();
        double cacheTime = doubleProperty("demuxer-cache-time", 0.0);
        if (std::isfinite(cacheTime) && cacheTime > 0.0) {
            if (cacheTime >= effectivePosition - 5.0) {
                return std::max(cacheTime - effectivePosition, 0.0);
            }
            double rawPosition = rawPositionSeconds();
            return std::max(cacheTime - rawPosition, 0.0);
        }

        double cacheDuration = doubleProperty("demuxer-cache-duration", 0.0);
        if (std::isfinite(cacheDuration) && cacheDuration > 0.0) {
            return cacheDuration;
        }
        return 0.0;
    }

    void removeExternalSubtitleTracks() {
        long long count = int64Property("track-list/count", 0);
        if (count <= 0) return;
        for (long long index = count - 1; index >= 0; index--) {
            std::string prefix = "track-list/" + std::to_string(index);
            std::string type = stringProperty((prefix + "/type").c_str(), "");
            bool external = flagProperty((prefix + "/external").c_str(), false);
            if (type == "sub" && external) {
                long long trackId = int64Property((prefix + "/id").c_str(), -1);
                if (trackId >= 0) {
                    command({"sub-remove", std::to_string(trackId)});
                }
            }
        }
    }

    std::string tracksJsonForType(const std::string &wantedType) {
        long long count = int64Property("track-list/count", 0);
        std::ostringstream json;
        json << "[";
        int logicalIndex = 0;
        bool first = true;
        for (long long index = 0; index < count; index++) {
            std::string prefix = "track-list/" + std::to_string(index);
            std::string type = stringProperty((prefix + "/type").c_str(), "");
            if (type != wantedType) continue;

            long long trackId = int64Property((prefix + "/id").c_str(), logicalIndex + 1);
            std::string title = trackStringAtIndex(index, "title");
            std::string language = trackStringAtIndex(index, "lang");
            std::string codec = trackStringAtIndex(index, "codec");
            std::string decoderDescription = trackStringAtIndex(index, "decoder-desc");
            std::string channels = trackStringAtIndex(index, "demux-channels");
            long long channelCount = int64Property((prefix + "/demux-channel-count").c_str(), 0);
            bool selected = flagProperty((prefix + "/selected").c_str(), false);
            bool forced = flagProperty((prefix + "/forced").c_str(), false);
            std::string label = formatTrackTitle(type, logicalIndex, title, language, codec, decoderDescription, channels, (int)channelCount);

            if (!first) json << ",";
            first = false;
            json << "{"
                 << "\"index\":" << logicalIndex << ","
                 << "\"id\":\"" << jsonEscape(std::to_string(trackId)) << "\","
                 << "\"label\":\"" << jsonEscape(label) << "\","
                 << "\"language\":\"" << jsonEscape(language) << "\","
                 << "\"codec\":\"" << jsonEscape(codec) << "\","
                 << "\"selected\":" << (selected ? "true" : "false") << ","
                 << "\"forced\":" << (forced ? "true" : "false")
                 << "}";
            logicalIndex++;
        }
        json << "]";
        return json.str();
    }

    std::string trackStringAtIndex(long long index, const std::string &field) {
        return trim(stringProperty(("track-list/" + std::to_string(index) + "/" + field).c_str(), ""));
    }

    std::string formatTrackTitle(
        const std::string &type,
        int index,
        const std::string &title,
        const std::string &language,
        const std::string &codec,
        const std::string &decoderDescription,
        const std::string &channels,
        int channelCount
    ) {
        std::string base = !trim(title).empty()
            ? trim(title)
            : (!trim(language).empty()
                ? trim(language)
                : (type == "sub" ? "Subtitle " + std::to_string(index + 1) : "Track " + std::to_string(index + 1)));
        std::string codecName = type == "sub" ? "" : codecDisplayName(codec);
        if (type != "sub" && codecName.empty()) codecName = codecDisplayName(decoderDescription);
        std::string channelName = type == "audio" ? channelLayoutName(channels, channelCount) : "";

        std::vector<std::string> details;
        for (const std::string &detail : {channelName, codecName}) {
            if (!detail.empty() && !containsCaseInsensitive(base, detail)) {
                details.push_back(detail);
            }
        }
        if (details.empty()) return base;
        std::string suffix;
        for (size_t detailIndex = 0; detailIndex < details.size(); detailIndex++) {
            if (detailIndex > 0) suffix += ", ";
            suffix += details[detailIndex];
        }
        return base + " (" + suffix + ")";
    }

    std::string channelLayoutName(const std::string &channels, int channelCount) {
        std::string normalized = trim(channels);
        if (!normalized.empty() && lowerCopy(normalized).rfind("unknown", 0) != 0) {
            std::string lower = lowerCopy(normalized);
            if (lower == "mono") return "Mono";
            if (lower == "stereo") return "Stereo";
            return normalized;
        }
        switch (channelCount) {
            case 1: return "Mono";
            case 2: return "Stereo";
            case 6: return "5.1";
            case 8: return "7.1";
            default: return channelCount > 0 ? std::to_string(channelCount) + "ch" : "";
        }
    }

    std::string codecDisplayName(const std::string &value) {
        std::string raw = trim(value);
        if (raw.empty()) return "";
        std::string codec = lowerCopy(raw);
        if (codec.find("eac3") != std::string::npos || codec.find("e-ac-3") != std::string::npos || codec.find("e ac-3") != std::string::npos) {
            return codec.find("joc") != std::string::npos || codec.find("atmos") != std::string::npos ? "E-AC-3-JOC" : "E-AC-3";
        }
        if (codec.find("truehd") != std::string::npos || codec.find("true hd") != std::string::npos) return "TrueHD";
        if (codec.find("ac3") != std::string::npos || codec.find("ac-3") != std::string::npos) return "AC-3";
        if (codec.find("dts-hd") != std::string::npos || codec.find("dtshd") != std::string::npos || codec.find("dts hd") != std::string::npos) return "DTS-HD";
        if (codec.find("dts") != std::string::npos || codec == "dca") return "DTS";
        if (codec.find("aac") != std::string::npos) return "AAC";
        if (codec.find("mp3") != std::string::npos || codec.find("mpeg audio") != std::string::npos) return "MP3";
        if (codec.find("mp2") != std::string::npos) return "MP2";
        if (codec.find("opus") != std::string::npos) return "Opus";
        if (codec.find("vorbis") != std::string::npos) return "Vorbis";
        if (codec.find("flac") != std::string::npos) return "FLAC";
        if (codec.find("alac") != std::string::npos) return "ALAC";
        if (codec.find("pcm") != std::string::npos || codec.find("wav") != std::string::npos) return "WAV";
        if (codec.find("pgs") != std::string::npos || codec.find("hdmv") != std::string::npos) return "PGS";
        if (codec.find("subrip") != std::string::npos || codec == "srt") return "SRT";
        if (codec.find("ass") != std::string::npos || codec.find("ssa") != std::string::npos) return "SSA";
        if (codec.find("webvtt") != std::string::npos || codec == "vtt") return "VTT";
        if (codec.find("ttml") != std::string::npos) return "TTML";
        if (codec.find("mov_text") != std::string::npos || codec.find("tx3g") != std::string::npos) return "TX3G";
        if (codec.find("dvb") != std::string::npos) return "DVB";
        return raw;
    }
};

LRESULT CALLBACK messageWindowProc(HWND hwnd, UINT message, WPARAM wParam, LPARAM lParam) {
    if (message == WM_NCCREATE) {
        auto *create = reinterpret_cast<CREATESTRUCTW *>(lParam);
        SetWindowLongPtrW(hwnd, GWLP_USERDATA, reinterpret_cast<LONG_PTR>(create->lpCreateParams));
        return TRUE;
    }
    auto *player = reinterpret_cast<WindowsMpvWebPlayer *>(GetWindowLongPtrW(hwnd, GWLP_USERDATA));
    switch (message) {
        case WM_NUVIO_TASK:
            if (player) player->processUiTasks();
            return 0;
        case WM_NUVIO_REVEAL:
            if (player) player->revealFromHiddenInput(wParam, (DWORD)lParam);
            return 0;
        case WM_TIMER:
            if (player && wParam == NUVIO_TIMER_ID) player->onTimer();
            return 0;
        case WM_NCDESTROY:
            SetWindowLongPtrW(hwnd, GWLP_USERDATA, 0);
            return 0;
        default:
            return DefWindowProcW(hwnd, message, wParam, lParam);
    }
}

LRESULT CALLBACK containerWindowProc(HWND hwnd, UINT message, WPARAM wParam, LPARAM lParam) {
    if (message == WM_NCCREATE) {
        auto *create = reinterpret_cast<CREATESTRUCTW *>(lParam);
        SetWindowLongPtrW(hwnd, GWLP_USERDATA, reinterpret_cast<LONG_PTR>(create->lpCreateParams));
        return TRUE;
    }
    auto *player = reinterpret_cast<WindowsMpvWebPlayer *>(GetWindowLongPtrW(hwnd, GWLP_USERDATA));
    switch (message) {
        case WM_KEYDOWN:
        case WM_SYSKEYDOWN:
            if (wParam == VK_F11) {
                if (player) player->sendPlayerEvent("toggleFullscreen", 0.0);
                return 0;
            }
            return DefWindowProcW(hwnd, message, wParam, lParam);
        case WM_LBUTTONDBLCLK:
            if (player) player->sendPlayerEvent("toggleFullscreen", 0.0);
            return 0;
        case WM_MOUSEMOVE:
        case WM_LBUTTONDOWN:
        case WM_RBUTTONDOWN:
        case WM_MBUTTONDOWN:
        case WM_MOUSEWHEEL:
            // Fallback reveal path for input that reaches the container
            // directly (mpv's VO child normally covers it, hence the
            // low-level hooks while hidden). No-op when already visible.
            if (player && player->webViewHidden) {
                POINT point = {};
                GetCursorPos(&point);
                player->noteHiddenInputActivity(0, 0, &point);
            }
            return DefWindowProcW(hwnd, message, wParam, lParam);
        case WM_SIZE: {
            LONG w = LOWORD(lParam);
            LONG h = HIWORD(lParam);
            if (player && player->controller && w > 0 && h > 0 &&
                (!player->lastWebBoundsValid ||
                 w != player->lastWebBounds.right || h != player->lastWebBounds.bottom)) {
                RECT webBounds = {0, 0, w, h};
                player->controller->put_Bounds(webBounds);
                player->lastWebBounds = webBounds;
                player->lastWebBoundsValid = true;
            }
            return 0;
        }
        case WM_ERASEBKGND: {
            RECT rect = {};
            GetClientRect(hwnd, &rect);
            FillRect((HDC)wParam, &rect, (HBRUSH)GetStockObject(BLACK_BRUSH));
            return 1;
        }
        case WM_NCDESTROY:
            SetWindowLongPtrW(hwnd, GWLP_USERDATA, 0);
            return 0;
        default:
            return DefWindowProcW(hwnd, message, wParam, lParam);
    }
}

// Low-level hooks, installed only while the controls WebView is hidden.
// They never swallow input; they just note activity over/for the player
// window so the chrome can reveal (the hidden WebView and the AWT host
// behind mpv's VO child window receive no pointer/key events themselves).
LRESULT CALLBACK revealMouseHookProc(int code, WPARAM wParam, LPARAM lParam) {
    if (code >= 0 && lParam) {
        switch (wParam) {
            case WM_MOUSEMOVE:
            case WM_LBUTTONDOWN:
            case WM_RBUTTONDOWN:
            case WM_MBUTTONDOWN:
            case WM_XBUTTONDOWN:
            case WM_MOUSEWHEEL: {
                WindowsMpvWebPlayer *player = gRevealHookPlayer.load();
                if (player) {
                    const auto *mouse = reinterpret_cast<const MSLLHOOKSTRUCT *>(lParam);
                    player->noteHiddenInputActivity(0, 0, &mouse->pt);
                }
                break;
            }
            default:
                break;
        }
    }
    return CallNextHookEx(nullptr, code, wParam, lParam);
}

LRESULT CALLBACK revealKeyboardHookProc(int code, WPARAM wParam, LPARAM lParam) {
    if (code >= 0 && lParam) {
        const auto *key = reinterpret_cast<const KBDLLHOOKSTRUCT *>(lParam);
        const bool injected = (key->flags & LLKHF_INJECTED) != 0;
        const DWORD vk = key->vkCode;
        const bool modifierOnly = vk == VK_SHIFT || vk == VK_CONTROL || vk == VK_MENU ||
            vk == VK_LSHIFT || vk == VK_RSHIFT || vk == VK_LCONTROL || vk == VK_RCONTROL ||
            vk == VK_LMENU || vk == VK_RMENU || vk == VK_LWIN || vk == VK_RWIN ||
            vk == VK_CAPITAL || vk == VK_VOLUME_MUTE || vk == VK_VOLUME_DOWN ||
            vk == VK_VOLUME_UP || vk == VK_MEDIA_NEXT_TRACK || vk == VK_MEDIA_PREV_TRACK ||
            vk == VK_MEDIA_STOP || vk == VK_MEDIA_PLAY_PAUSE;
        if (!injected && !modifierOnly) {
            WindowsMpvWebPlayer *player = gRevealHookPlayer.load();
            if (player) {
                if (wParam == WM_KEYDOWN || wParam == WM_SYSKEYDOWN) {
                    player->noteHiddenInputActivity(1, vk, nullptr);
                } else if (wParam == WM_KEYUP || wParam == WM_SYSKEYUP) {
                    player->noteHiddenInputActivity(2, vk, nullptr);
                }
            }
        }
    }
    return CallNextHookEx(nullptr, code, wParam, lParam);
}

std::mutex gPlayerMutex;
std::unordered_map<jlong, std::shared_ptr<WindowsMpvWebPlayer>> gPlayers;
jlong gNextPlayerHandle = 1;

jlong registerPlayer(const std::shared_ptr<WindowsMpvWebPlayer> &player) {
    std::lock_guard<std::mutex> lock(gPlayerMutex);
    const jlong handle = gNextPlayerHandle++;
    gPlayers.emplace(handle, player);
    return handle;
}

std::shared_ptr<WindowsMpvWebPlayer> playerFromHandle(jlong handle) {
    std::lock_guard<std::mutex> lock(gPlayerMutex);
    auto it = gPlayers.find(handle);
    return it == gPlayers.end() ? nullptr : it->second;
}

} // namespace

BOOL APIENTRY DllMain(HMODULE module, DWORD reason, LPVOID) {
    if (reason == DLL_PROCESS_ATTACH) {
        gModule = module;
        DisableThreadLibraryCalls(module);
    }
    return TRUE;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_create(
    JNIEnv *env,
    jobject,
    jlong hostViewPtr,
    jstring sourceUrl,
    jobjectArray headerLines,
    jstring lavfOptions,
    jboolean playWhenReady,
    jlong initialPositionMs,
    jfloat initialProgressFraction,
    jstring controlsPageUrl,
    jint decoderPriority,
    jboolean nvidiaRtxSuperResolutionEnabled,
    jboolean nvidiaRtxHdrEnabled,
    jobject eventSink
) {
    HWND hostHwnd = (HWND)(intptr_t)hostViewPtr;
    std::string sourceUrlText = jstringToUtf8(env, sourceUrl);
    std::vector<std::string> headerLineValues = jstringArrayToVector(env, headerLines);
    std::string controlsPageUrlText = jstringToUtf8(env, controlsPageUrl);
    JavaVM *javaVm = nullptr;
    env->GetJavaVM(&javaVm);

    jobject eventSinkRef = nullptr;
    jmethodID eventMethod = nullptr;
    jmethodID logMethod = nullptr;
    if (eventSink) {
        eventSinkRef = env->NewGlobalRef(eventSink);
        jclass eventSinkClass = env->GetObjectClass(eventSink);
        eventMethod = env->GetMethodID(eventSinkClass, "onPlayerEvent", "(Ljava/lang/String;D)V");
        logMethod = env->GetMethodID(eventSinkClass, "onPlayerLog", "(Ljava/lang/String;ILjava/lang/String;)V");
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            logMethod = nullptr;
        }
        env->DeleteLocalRef(eventSinkClass);
        if (!eventMethod) {
            if (eventSinkRef) env->DeleteGlobalRef(eventSinkRef);
            throwJavaError(env, "Native player event sink is missing onPlayerEvent(String, Double).");
            return 0;
        }
    }

    auto player = std::make_shared<WindowsMpvWebPlayer>();
    player->lavfOptions = jstringToUtf8(env, lavfOptions);
    player->initialProgressFraction = initialProgressFraction;
    try {
        player->initialize(
            hostHwnd,
            sourceUrlText,
            headerLineValues,
            playWhenReady == JNI_TRUE,
            initialPositionMs,
            controlsPageUrlText,
            javaVm,
            decoderPriority,
            nvidiaRtxSuperResolutionEnabled == JNI_TRUE,
            nvidiaRtxHdrEnabled == JNI_TRUE,
            eventSinkRef,
            eventMethod,
            logMethod
        );
    } catch (const std::exception &error) {
        player->shutdown();
        throwJavaError(env, error.what());
        return 0;
    }

    return registerPlayer(player);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_warmupWebView2(JNIEnv *env, jobject, jstring controlsPageUrl) {
    std::string controlsPageUrlText = jstringToUtf8(env, controlsPageUrl);
    return startWebView2Warmup(controlsPageUrlText) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_shutdownWebView2Warmup(JNIEnv *, jobject) {
    stopWebView2Warmup();
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setWindowsDisplaySleepInhibited(JNIEnv *, jobject, jboolean inhibited) {
    return setDisplaySleepInhibited(inhibited == JNI_TRUE) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_dispose(JNIEnv *, jobject, jlong handle) {
    std::shared_ptr<WindowsMpvWebPlayer> player;
    {
        std::lock_guard<std::mutex> lock(gPlayerMutex);
        auto entry = gPlayers.extract(handle);
        if (entry.empty()) return;
        player = std::move(entry.mapped());
    }
    player->shutdown();
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_updateControls(JNIEnv *env, jobject, jlong handle, jstring controlsJson) {
    auto player = playerFromHandle(handle);
    std::string controlsJsonText = jstringToUtf8(env, controlsJson);
    if (player) player->updateControlsJson(controlsJsonText);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_requestFocus(JNIEnv *, jobject, jlong handle) {
    auto player = playerFromHandle(handle);
    if (player) player->requestFocus();
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_beginWindowDrag(JNIEnv *, jobject, jlong handle) {
    auto player = playerFromHandle(handle);
    if (player) player->beginWindowDrag();
}

static LRESULT CALLBACK pipWindowSubclassProc(HWND hwnd, UINT message, WPARAM wParam, LPARAM lParam) {
    WNDPROC oldProc = reinterpret_cast<WNDPROC>(GetPropW(hwnd, L"NuvioPipOldProc"));

    if (message == WM_NCCALCSIZE) {
        return 0;
    }

    if (message == WM_NCHITTEST) {
        POINT pt = { GET_X_LPARAM(lParam), GET_Y_LPARAM(lParam) };
        RECT rc = {};
        GetWindowRect(hwnd, &rc);
        const int border = 8;
        bool left = (pt.x >= rc.left && pt.x < rc.left + border);
        bool right = (pt.x < rc.right && pt.x >= rc.right - border);
        bool top = (pt.y >= rc.top && pt.y < rc.top + border);
        bool bottom = (pt.y < rc.bottom && pt.y >= rc.bottom - border);

        if (top && left) return HTTOPLEFT;
        if (top && right) return HTTOPRIGHT;
        if (bottom && left) return HTBOTTOMLEFT;
        if (bottom && right) return HTBOTTOMRIGHT;
        if (left) return HTLEFT;
        if (right) return HTRIGHT;
        if (top) return HTTOP;
        if (bottom) return HTBOTTOM;
        return HTCLIENT;
    }

    if (message == WM_SIZING) {
        PRECT rc = reinterpret_cast<PRECT>(lParam);
        float ratio = 16.0f / 9.0f;
        HANDLE prop = GetPropW(hwnd, L"NuvioPipRatio");
        if (prop) {
            float r = static_cast<float>(reinterpret_cast<uintptr_t>(prop)) / 10000.0f;
            if (r > 0.05f) ratio = r;
        }

        int minWinW = 320;
        int minWinH = std::max<int>(180, static_cast<int>(std::round(minWinW / ratio)));

        int currentW = std::max<int>(1, rc->right - rc->left);
        int currentH = std::max<int>(1, rc->bottom - rc->top);

        switch (wParam) {
            case WMSZ_LEFT: {
                int winW = std::max<int>(minWinW, currentW);
                int winH = std::max<int>(minWinH, static_cast<int>(std::round(winW / ratio)));
                rc->left = rc->right - winW;
                rc->top = rc->bottom - winH;
                return TRUE;
            }
            case WMSZ_RIGHT: {
                int winW = std::max<int>(minWinW, currentW);
                int winH = std::max<int>(minWinH, static_cast<int>(std::round(winW / ratio)));
                rc->right = rc->left + winW;
                rc->bottom = rc->top + winH;
                return TRUE;
            }
            case WMSZ_TOP: {
                int winH = std::max<int>(minWinH, currentH);
                int winW = std::max<int>(minWinW, static_cast<int>(std::round(winH * ratio)));
                rc->top = rc->bottom - winH;
                rc->right = rc->left + winW;
                return TRUE;
            }
            case WMSZ_BOTTOM: {
                int winH = std::max<int>(minWinH, currentH);
                int winW = std::max<int>(minWinW, static_cast<int>(std::round(winH * ratio)));
                rc->bottom = rc->top + winH;
                rc->right = rc->left + winW;
                return TRUE;
            }
            case WMSZ_BOTTOMRIGHT: {
                int winW, winH;
                if ((float)currentW / (float)currentH > ratio) {
                    winW = std::max<int>(minWinW, currentW);
                    winH = std::max<int>(minWinH, static_cast<int>(std::round(winW / ratio)));
                } else {
                    winH = std::max<int>(minWinH, currentH);
                    winW = std::max<int>(minWinW, static_cast<int>(std::round(winH * ratio)));
                }
                rc->right = rc->left + winW;
                rc->bottom = rc->top + winH;
                return TRUE;
            }
            case WMSZ_BOTTOMLEFT: {
                int winW, winH;
                if ((float)currentW / (float)currentH > ratio) {
                    winW = std::max<int>(minWinW, currentW);
                    winH = std::max<int>(minWinH, static_cast<int>(std::round(winW / ratio)));
                } else {
                    winH = std::max<int>(minWinH, currentH);
                    winW = std::max<int>(minWinW, static_cast<int>(std::round(winH * ratio)));
                }
                rc->left = rc->right - winW;
                rc->bottom = rc->top + winH;
                return TRUE;
            }
            case WMSZ_TOPRIGHT: {
                int winW, winH;
                if ((float)currentW / (float)currentH > ratio) {
                    winW = std::max<int>(minWinW, currentW);
                    winH = std::max<int>(minWinH, static_cast<int>(std::round(winW / ratio)));
                } else {
                    winH = std::max<int>(minWinH, currentH);
                    winW = std::max<int>(minWinW, static_cast<int>(std::round(winH * ratio)));
                }
                rc->right = rc->left + winW;
                rc->top = rc->bottom - winH;
                return TRUE;
            }
            case WMSZ_TOPLEFT: {
                int winW, winH;
                if ((float)currentW / (float)currentH > ratio) {
                    winW = std::max<int>(minWinW, currentW);
                    winH = std::max<int>(minWinH, static_cast<int>(std::round(winW / ratio)));
                } else {
                    winH = std::max<int>(minWinH, currentH);
                    winW = std::max<int>(minWinW, static_cast<int>(std::round(winH * ratio)));
                }
                rc->left = rc->right - winW;
                rc->top = rc->bottom - winH;
                return TRUE;
            }
            default:
                break;
        }
    }

    if (message == WM_GETMINMAXINFO) {
        LPMINMAXINFO mmi = reinterpret_cast<LPMINMAXINFO>(lParam);
        mmi->ptMinTrackSize.x = 320;
        mmi->ptMinTrackSize.y = 180;
        return 0;
    }

    if (message == WM_ERASEBKGND) {
        HDC hdc = reinterpret_cast<HDC>(wParam);
        RECT rc = {};
        GetClientRect(hwnd, &rc);
        FillRect(hdc, &rc, static_cast<HBRUSH>(GetStockObject(BLACK_BRUSH)));
        return 1;
    }

    if (message == WM_ENTERSIZEMOVE) {
        HANDLE playerProp = GetPropW(hwnd, L"NuvioPipPlayer");
        if (playerProp) {
            jlong playerHandle = static_cast<jlong>(reinterpret_cast<intptr_t>(playerProp));
            auto player = playerFromHandle(playerHandle);
            if (player) {
                player->notifyNativeResizeStarted();
            }
        }
    }

    if (message == WM_WINDOWPOSCHANGED) {
        LRESULT res = oldProc ? CallWindowProcW(oldProc, hwnd, message, wParam, lParam)
                              : DefWindowProcW(hwnd, message, wParam, lParam);
        WINDOWPOS* wp = reinterpret_cast<WINDOWPOS*>(lParam);
        if (!(wp->flags & SWP_NOSIZE) && wp->cx > 0 && wp->cy > 0) {
            RECT clientRect = {};
            GetClientRect(hwnd, &clientRect);
            int w = clientRect.right - clientRect.left;
            int h = clientRect.bottom - clientRect.top;
            if (w > 0 && h > 0) {
                HANDLE playerProp = GetPropW(hwnd, L"NuvioPipPlayer");
                if (playerProp) {
                    jlong playerHandle = static_cast<jlong>(reinterpret_cast<intptr_t>(playerProp));
                    auto player = playerFromHandle(playerHandle);
                    if (player) {
                        player->syncNativeBounds(w, h);
                    }
                }
            }
        }
        return res;
    }

    if (message == WM_EXITSIZEMOVE) {
        LRESULT res = oldProc ? CallWindowProcW(oldProc, hwnd, message, wParam, lParam)
                              : DefWindowProcW(hwnd, message, wParam, lParam);
        HANDLE playerProp = GetPropW(hwnd, L"NuvioPipPlayer");
        if (playerProp) {
            jlong playerHandle = static_cast<jlong>(reinterpret_cast<intptr_t>(playerProp));
            auto player = playerFromHandle(playerHandle);
            if (player) {
                RECT clientRect = {};
                GetClientRect(hwnd, &clientRect);
                int w = clientRect.right - clientRect.left;
                int h = clientRect.bottom - clientRect.top;
                if (w > 0 && h > 0) {
                    player->syncNativeBounds(w, h);
                }
                player->notifyNativeResizeEnded();
                player->requestFocus();
            }
        }
        return res;
    }

    if (message == WM_NCDESTROY) {
        RemovePropW(hwnd, L"NuvioPipRatio");
        RemovePropW(hwnd, L"NuvioPipPlayer");
        RemovePropW(hwnd, L"NuvioPipOldProc");
        if (oldProc) {
            SetWindowLongPtrW(hwnd, GWLP_WNDPROC, reinterpret_cast<LONG_PTR>(oldProc));
            return CallWindowProcW(oldProc, hwnd, message, wParam, lParam);
        }
        return DefWindowProcW(hwnd, message, wParam, lParam);
    }

    if (oldProc) {
        return CallWindowProcW(oldProc, hwnd, message, wParam, lParam);
    }
    return DefWindowProcW(hwnd, message, wParam, lParam);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setWindowResizable(
    JNIEnv *, jobject, jlong windowHwnd, jboolean enabled
) {
    HWND window = (HWND)(intptr_t)windowHwnd;
    if (!window || !IsWindow(window)) return;
    LONG_PTR style = GetWindowLongPtrW(window, GWL_STYLE);
    if (enabled == JNI_TRUE) {
        style |= (WS_THICKFRAME | WS_CLIPCHILDREN);
        style &= ~(WS_CAPTION | WS_SYSMENU | WS_MAXIMIZEBOX | WS_MINIMIZEBOX);
        if (!GetPropW(window, L"NuvioPipOldProc")) {
            WNDPROC oldProc = reinterpret_cast<WNDPROC>(
                SetWindowLongPtrW(window, GWLP_WNDPROC, reinterpret_cast<LONG_PTR>(pipWindowSubclassProc))
            );
            if (oldProc) {
                SetPropW(window, L"NuvioPipOldProc", reinterpret_cast<HANDLE>(oldProc));
            }
        }
        MARGINS margins = { 1, 1, 1, 1 };
        DwmExtendFrameIntoClientArea(window, &margins);
        DWORD cornerPreference = kDwmwcpRound;
        setDwmWindowAttribute(window, kDwmwaWindowCornerPreference, &cornerPreference, sizeof(cornerPreference));
        COLORREF borderColor = RGB(65, 65, 65);
        setDwmWindowAttribute(window, kDwmwaBorderColor, &borderColor, sizeof(borderColor));
        COLORREF captionColor = RGB(0, 0, 0);
        setDwmWindowAttribute(window, kDwmwaCaptionColor, &captionColor, sizeof(captionColor));
    } else {
        style &= ~(WS_THICKFRAME | WS_MAXIMIZEBOX | WS_MINIMIZEBOX);
        WNDPROC oldProc = reinterpret_cast<WNDPROC>(GetPropW(window, L"NuvioPipOldProc"));
        if (oldProc) {
            SetWindowLongPtrW(window, GWLP_WNDPROC, reinterpret_cast<LONG_PTR>(oldProc));
            RemovePropW(window, L"NuvioPipOldProc");
        }
        RemovePropW(window, L"NuvioPipPlayer");
        RemovePropW(window, L"NuvioPipRatio");
    }
    SetWindowLongPtrW(window, GWL_STYLE, style);
    SetWindowPos(window, nullptr, 0, 0, 0, 0,
        SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_FRAMECHANGED);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setWindowAspectRatio(
    JNIEnv *, jobject, jlong windowHwnd, jfloat ratio
) {
    HWND window = (HWND)(intptr_t)windowHwnd;
    if (!window || !IsWindow(window)) return;
    if (ratio <= 0.05f) return;
    uintptr_t ratioInt = static_cast<uintptr_t>(std::round(ratio * 10000.0f));
    SetPropW(window, L"NuvioPipRatio", reinterpret_cast<HANDLE>(ratioInt));
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_layoutNativeSubviews(
    JNIEnv *, jobject, jlong handle
) {
    auto player = playerFromHandle(handle);
    if (player) {
        player->layoutNativeSubviewsAsync();
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_reparentSurfaceNative(JNIEnv *, jobject, jlong handle, jlong hostViewPtr) {
    auto player = playerFromHandle(handle);
    if (!player) return JNI_FALSE;
    HWND host = (HWND)(intptr_t)hostViewPtr;
    if (!host || !IsWindow(host)) return JNI_FALSE;
    if (!player->reparentSurface(host)) return JNI_FALSE;
    // Only tag the PiP root window with the player once the surface is
    // really in it; the window proc uses this for drag/resize.
    HWND rootWindow = GetAncestor(host, GA_ROOT);
    if (rootWindow && IsWindow(rootWindow) && GetPropW(rootWindow, L"NuvioPipOldProc")) {
        SetPropW(rootWindow, L"NuvioPipPlayer", reinterpret_cast<HANDLE>(static_cast<intptr_t>(handle)));
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setPaused(JNIEnv *, jobject, jlong handle, jboolean paused) {
    auto player = playerFromHandle(handle);
    if (player) player->setPaused(paused == JNI_TRUE);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_seekTo(JNIEnv *, jobject, jlong handle, jlong positionMs) {
    auto player = playerFromHandle(handle);
    if (player) player->seekToMilliseconds(positionMs);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_seekBy(JNIEnv *, jobject, jlong handle, jlong offsetMs) {
    auto player = playerFromHandle(handle);
    if (player) player->seekByMilliseconds(offsetMs);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setSpeed(JNIEnv *, jobject, jlong handle, jfloat speed) {
    auto player = playerFromHandle(handle);
    if (player) player->setSpeed(speed);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_adjustVolume(JNIEnv *, jobject, jlong handle, jfloat delta) {
    auto player = playerFromHandle(handle);
    if (player) player->adjustVolume(delta);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setVolume(JNIEnv *, jobject, jlong handle, jfloat level) {
    auto player = playerFromHandle(handle);
    if (player) player->setVolume(level);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_durationMs(JNIEnv *, jobject, jlong handle) {
    auto player = playerFromHandle(handle);
    return player ? player->durationMs() : 0;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_positionMs(JNIEnv *, jobject, jlong handle) {
    auto player = playerFromHandle(handle);
    return player ? player->positionMs() : 0;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_bufferedPositionMs(JNIEnv *, jobject, jlong handle) {
    auto player = playerFromHandle(handle);
    return player ? player->bufferedPositionMs() : 0;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_isLoading(JNIEnv *, jobject, jlong handle) {
    auto player = playerFromHandle(handle);
    return player && player->isLoading() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_isEnded(JNIEnv *, jobject, jlong handle) {
    auto player = playerFromHandle(handle);
    return player && player->isEnded() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_isPaused(JNIEnv *, jobject, jlong handle) {
    auto player = playerFromHandle(handle);
    return !player || player->isPaused() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jfloat JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_speed(JNIEnv *, jobject, jlong handle) {
    auto player = playerFromHandle(handle);
    return player ? (jfloat)player->speed() : 1.0f;
}

extern "C" JNIEXPORT jfloat JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_volume(JNIEnv *, jobject, jlong handle) {
    auto player = playerFromHandle(handle);
    return player ? (jfloat)player->volume() : 1.0f;
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setResizeMode(JNIEnv *, jobject, jlong handle, jint mode) {
    auto player = playerFromHandle(handle);
    if (player) player->setResizeMode(mode);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_audioTracksJson(JNIEnv *env, jobject, jlong handle) {
    auto player = playerFromHandle(handle);
    return newJavaStringUtf8(env, player ? player->audioTracksJson() : "[]");
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_stringProperty(JNIEnv *env, jobject, jlong handle, jstring name) {
    auto player = playerFromHandle(handle);
    return newJavaStringUtf8(env, player ? player->mpvStringProperty(jstringToUtf8(env, name).c_str()) : "");
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setStringProperty(JNIEnv *env, jobject, jlong handle, jstring name, jstring value) {
    auto player = playerFromHandle(handle);
    if (!player) return JNI_FALSE;
    // Named locals (not temporaries) so the c_str() pointer's lifetime is
    // obvious; jstringToUtf8 maps null name/value to "", which mpv rejects
    // for the name and treats as clearing the property for the value,
    // matching the Linux/macOS bridges.
    std::string propertyName = jstringToUtf8(env, name);
    if (propertyName.empty()) return JNI_FALSE;
    std::string propertyValue = jstringToUtf8(env, value);
    return player->mpvSetStringProperty(propertyName.c_str(), propertyValue) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setLogLevel(JNIEnv *, jobject, jlong handle, jboolean verbose) {
    auto player = playerFromHandle(handle);
    if (player) player->setLogLevel(verbose == JNI_TRUE);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_subtitleTracksJson(JNIEnv *env, jobject, jlong handle) {
    auto player = playerFromHandle(handle);
    return newJavaStringUtf8(env, player ? player->subtitleTracksJson() : "[]");
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_selectAudioTrack(JNIEnv *, jobject, jlong handle, jint trackId) {
    auto player = playerFromHandle(handle);
    if (player) player->selectAudioTrackId(trackId);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setAudioLanguages(JNIEnv *env, jobject, jlong handle, jstring languages) {
    auto player = playerFromHandle(handle);
    if (player) player->setAudioLanguages(jstringToUtf8(env, languages));
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_selectSubtitleTrack(JNIEnv *, jobject, jlong handle, jint trackId) {
    auto player = playerFromHandle(handle);
    if (player) player->selectSubtitleTrackId(trackId);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_addSubtitleUrl(JNIEnv *env, jobject, jlong handle, jstring url) {
    auto player = playerFromHandle(handle);
    if (player) player->addSubtitleUrl(jstringToUtf8(env, url));
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_clearExternalSubtitles(JNIEnv *, jobject, jlong handle) {
    auto player = playerFromHandle(handle);
    if (player) player->removeExternalSubtitles();
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_clearExternalSubtitlesAndSelect(JNIEnv *, jobject, jlong handle, jint trackId) {
    auto player = playerFromHandle(handle);
    if (player) player->removeExternalSubtitlesAndSelect(trackId);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_applyWindowChrome(
    JNIEnv *,
    jobject,
    jlong windowHwnd,
    jboolean darkMode,
    jint captionColorRgb,
    jint borderColorRgb,
    jint textColorRgb
) {
    HWND hwnd = (HWND)(intptr_t)windowHwnd;
    applyDwmWindowChrome(
        hwnd,
        darkMode == JNI_TRUE,
        rgbIntToColorRef(captionColorRgb),
        rgbIntToColorRef(borderColorRgb),
        rgbIntToColorRef(textColorRgb)
    );

    // The window's default class brush is white, so any region Windows erases before Skia
    // repaints it flashes white. Erase to black instead; against the near-black UI it is
    // invisible even if a repaint lags.
    if (hwnd && IsWindow(hwnd)) {
        SetClassLongPtrW(hwnd, GCLP_HBRBACKGROUND, (LONG_PTR)GetStockObject(BLACK_BRUSH));
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setWindowBorderlessFullscreen(
    JNIEnv *,
    jobject,
    jlong windowHwnd,
    jboolean fullscreen,
    jint x,
    jint y,
    jint width,
    jint height
) {
    setBorderlessFullscreen(
        (HWND)(intptr_t)windowHwnd,
        fullscreen == JNI_TRUE,
        x,
        y,
        width,
        height
    );
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setSubtitleVisible(JNIEnv *, jobject, jlong handle, jboolean visible) {
    auto player = playerFromHandle(handle);
    if (player) player->setSubtitleVisible(visible == JNI_TRUE);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setSubtitleDelayMs(JNIEnv *, jobject, jlong handle, jint delayMs) {
    auto player = playerFromHandle(handle);
    if (player) player->setSubtitleDelayMs(delayMs);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_applySubtitleStyle(
    JNIEnv *env,
    jobject,
    jlong handle,
    jstring textColor,
    jstring backgroundColor,
    jstring outlineColor,
    jfloat outlineSize,
    jboolean bold,
    jfloat fontSize,
    jint subPos,
    jboolean useLibass,
    jboolean stripSdh
) {
    auto player = playerFromHandle(handle);
    if (!player) return;
    player->applySubtitleStyle(
        jstringToUtf8(env, textColor),
        jstringToUtf8(env, backgroundColor),
        jstringToUtf8(env, outlineColor),
        outlineSize,
        bold == JNI_TRUE,
        fontSize,
        subPos,
        useLibass == JNI_TRUE,
        stripSdh == JNI_TRUE
    );
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setSubtitleAppearance(
    JNIEnv *env,
    jobject,
    jlong handle,
    jstring font,
    jstring fontsDir,
    jstring shadowColor,
    jfloat shadowOffset,
    jfloat shadowBlur
) {
    auto player = playerFromHandle(handle);
    if (!player) return;
    player->applySubtitleAppearance(
        jstringToUtf8(env, font),
        jstringToUtf8(env, fontsDir),
        jstringToUtf8(env, shadowColor),
        shadowOffset,
        shadowBlur
    );
}
