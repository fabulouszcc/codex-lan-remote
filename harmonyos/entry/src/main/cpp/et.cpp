#include <napi/native_api.h>
#include <arpa/inet.h>
#include <sys/socket.h>
#include <unistd.h>
#include <string>

// The upstream easytier-ios crate is a portable static C ABI around easytier-ffi.
// Only the app's own instance is started/stopped. Never export diagnostic data.
#ifdef CODEX_LAN_ET
extern "C" int easytier_ios_run_instance(const char *);
extern "C" int easytier_ios_delete_instance(const char *);
#endif
namespace {
napi_value boolean(napi_env env, bool value) {
    napi_value result;
    napi_get_boolean(env, value, &result);
    return result;
}

napi_value available(napi_env env, napi_callback_info) {
#ifdef CODEX_LAN_ET
    return boolean(env, true);
#else
    return boolean(env, false);
#endif
}

napi_value reservePort(napi_env env, napi_callback_info) {
    int fd = socket(AF_INET, SOCK_STREAM, 0);
    sockaddr_in addr{};
    addr.sin_family = AF_INET;
    addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    socklen_t size = sizeof(addr);
    auto ptr = reinterpret_cast<sockaddr*>(&addr);
    int port = 0;
    if (fd >= 0) {
        if (bind(fd, ptr, size) == 0 && getsockname(fd, ptr, &size) == 0) port = ntohs(addr.sin_port);
        close(fd);
    }
    napi_value value;
    napi_create_int32(env, port, &value);
    return value;
}

template<bool create>
napi_value update(napi_env env, napi_callback_info info) {
#ifdef CODEX_LAN_ET
    size_t argc = 1, bytes = 0;
    napi_value arg;
    if (napi_get_cb_info(env, info, &argc, &arg, nullptr, nullptr) != napi_ok || argc != 1 ||
        napi_get_value_string_utf8(env, arg, nullptr, 0, &bytes) != napi_ok || !bytes || bytes > 16384) return boolean(env, false);
    std::string value(bytes + 1, '\0');
    size_t copied = 0;
    if (napi_get_value_string_utf8(env, arg, value.data(), value.size(), &copied) != napi_ok ||
        copied != bytes || value.find('\0') != bytes) return boolean(env, false);
    if (create) return boolean(env, easytier_ios_run_instance(value.c_str()) == 0);
    return boolean(env, value.rfind("codex-hm-", 0) == 0 && easytier_ios_delete_instance(value.c_str()) == 0);
#else
    return boolean(env, false);
#endif
}

napi_value init(napi_env env, napi_value exports) {
    napi_property_descriptor methods[] = {
        {"available", nullptr, available, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"reservePort", nullptr, reservePort, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"start", nullptr, update<true>, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"stop", nullptr, update<false>, nullptr, nullptr, nullptr, napi_default, nullptr}
    };
    napi_define_properties(env, exports, sizeof(methods) / sizeof(methods[0]), methods);
    return exports;
}
napi_module module = {1, 0, nullptr, init, "codexet", nullptr, {nullptr}};
}
extern "C" __attribute__((constructor)) void registerCodexEt() { napi_module_register(&module); }
