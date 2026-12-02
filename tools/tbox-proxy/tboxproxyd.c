#define _GNU_SOURCE
#include <dbus/dbus.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <fcntl.h>
#include <time.h>
#include <errno.h>

/* 诊断计数：全进程累计（跨重连），供 state 行与 stderr 使用。 */
static int sig_count = 0;
static int comdata_count = 0;
/* 首次命中油温帧时打印一次整帧 hex，便于冷车标定。 */
static int first_frame_logged = 0;

/* 状态文件带 ver；app 据此判断常驻代理版本，不一致时重新部署并按新协议替换旧代理。 */
#define PROXY_STATE_VERSION 3

static char *read_addr(const char *path) {
    FILE *f = fopen(path, "r");
    if (!f) return NULL;
    char buf[1024]; size_t n = fread(buf,1,sizeof(buf)-1,f); fclose(f); buf[n]=0;
    /* 兼容 `unix:path=...` 与 `unix:abstract=...,guid=...`：从 "unix:" 复制到行尾。 */
    char *p = strstr(buf, "unix:");
    if (!p) return NULL;
    char *end = p; while (*end && *end != '\n' && *end != '\r') end++;
    *end = 0;
    return strdup(p);
}

static int bus_has_name(DBusConnection *c, const char *wanted) {
    DBusError e; dbus_error_init(&e);
    DBusMessage *m = dbus_message_new_method_call(
        "org.freedesktop.DBus", "/org/freedesktop/DBus",
        "org.freedesktop.DBus", "ListNames");
    if (!m) return 0;
    DBusMessage *r = dbus_connection_send_with_reply_and_block(c, m, 2000, &e);
    dbus_message_unref(m);
    if (!r) { dbus_error_free(&e); return 0; }
    int found = 0;
    DBusMessageIter it, arr;
    if (dbus_message_iter_init(r, &it) && dbus_message_iter_get_arg_type(&it) == DBUS_TYPE_ARRAY) {
        dbus_message_iter_recurse(&it, &arr);
        while (dbus_message_iter_get_arg_type(&arr) == DBUS_TYPE_STRING) {
            const char *name = NULL;
            dbus_message_iter_get_basic(&arr, &name);
            if (name && strcmp(name, wanted) == 0) { found = 1; break; }
            dbus_message_iter_next(&arr);
        }
    }
    dbus_message_unref(r);
    return found;
}

/* 把字节数组编码为小写 hex 字符串；最多 max_bytes 字节，dst 需 2*max_bytes+1。 */
static void hex_encode(char *dst, size_t dst_size, const unsigned char *data, int n, int max_bytes) {
    int limit = n < max_bytes ? n : max_bytes;
    size_t w = 0;
    for (int i = 0; i < limit && w + 3 < dst_size; i++) {
        w += (size_t)snprintf(dst + w, dst_size - w, "%02x", data[i]);
    }
    dst[w] = 0;
}

/* 命中帧额外写 hex=<整条 ay 数组小写 hex，≤64B> 放在 " msg=" 前（Kotlin 端按 " msg=" 切分）；
   只处理以 0x24 0x10/0x06 开头的直出帧（本车 TBOX D-Bus comdata_mcutohal）。 */
static void write_state_frame(const char *out, int raw, int len, int ok,
                              const unsigned char *frame, int frame_n, const char *msg) {
    char tmp[1024]; snprintf(tmp,sizeof(tmp),"%s.tmp",out);
    int fd = open(tmp, O_WRONLY|O_CREAT|O_TRUNC, 0644);
    if (fd < 0) return;
    char b[768];
    int n;
    if (ok && frame != NULL && frame_n > 0) {
        char hex[2*64+1];
        hex_encode(hex, sizeof(hex), frame, frame_n, 64);
        n = snprintf(b,sizeof(b),
                     "ts=%lld ok=%d raw=%d len=%d sigs=%d comdata=%d ver=%d hex=%s msg=%s\n",
                     (long long)time(NULL)*1000, ok, raw, len, sig_count, comdata_count,
                     PROXY_STATE_VERSION, hex, msg?msg:"");
    } else {
        n = snprintf(b,sizeof(b),
                     "ts=%lld ok=%d raw=%d len=%d sigs=%d comdata=%d ver=%d msg=%s\n",
                     (long long)time(NULL)*1000, ok, raw, len, sig_count, comdata_count,
                     PROXY_STATE_VERSION, msg?msg:"");
    }
    write(fd,b,n); close(fd); rename(tmp,out);
}

static void write_state(const char *out, int raw, int len, int ok, const char *msg) {
    write_state_frame(out, raw, len, ok, NULL, 0, msg);
}

int main(int argc, char **argv) {
    const char *addrfile = "/tbox/.default-msgbus-session-address";
    const char *out = argc > 2 ? argv[2] : "/data/local/tmp/.tbox_oil";
    char *addr = argc > 1 && argv[1][0] ? strdup(argv[1]) : read_addr(addrfile);
    if (!addr) { write_state(out,0,0,0,"no bus address"); return 1; }
    setenv("DBUS_SESSION_BUS_ADDRESS", addr, 1);
    write_state(out,0,0,0,"connecting");
    /* 诊断用：最多打印前 20 条 comdata 信号，防止刷屏。 */
    int comdata_seen = 0;
    for (;;) {
        DBusError err; dbus_error_init(&err);
        DBusConnection *c = dbus_bus_get_private(DBUS_BUS_SESSION, &err);
        if (!c) { write_state(out,0,0,0,err.message?err.message:"dbus_bus_get failed"); dbus_error_free(&err); sleep(1); continue; }
        dbus_connection_set_exit_on_disconnect(c, 0);
        const char *unique = dbus_bus_get_unique_name(c);
        int mcu_up = bus_has_name(c, "com.yuantel.tbox.mcu");
        fprintf(stderr, "bus=%s unique=%s mcu_service=%d\n", addr, unique ? unique : "?", mcu_up);
        fflush(stderr);

        // 订阅所有 signal：除目标外还用于判断“总线活着但 mcu-service 没发数据”。
        dbus_bus_add_match(c, "type='signal'", &err);
        if (dbus_error_is_set(&err)) { write_state(out,0,0,0,err.message); dbus_error_free(&err); dbus_connection_close(c); dbus_connection_unref(c); sleep(1); continue; }
        dbus_connection_flush(c);
        write_state(out,0,0,0,mcu_up ? "connected mcu=1" : "connected mcu=0");

        /* 主循环用 read_write + pop_message：read_write_dispatch 会自行 dispatch，
           而本程序没有 filter/handler，消息会被静默丢弃（connected mcu=1 也收不到 signal）。 */
        time_t last_sig_at = time(NULL);
        time_t last_diag_state = 0;
        int need_mcu_recheck = 0;
        while (dbus_connection_read_write(c, 1000)) {
            DBusMessage *m;
            while ((m = dbus_connection_pop_message(c)) != NULL) {
                if (dbus_message_is_signal(m, "org.freedesktop.DBus", "NameOwnerChanged")) {
                    /* bus_has_name() 内部是 send_with_reply_and_block（会嵌套 dispatch），
                       不在 pop 循环里调用，只置标志，退出内层循环后再重查。 */
                    need_mcu_recheck = 1;
                }
                if (dbus_message_get_type(m) == DBUS_MESSAGE_TYPE_SIGNAL) {
                    sig_count++;
                    last_sig_at = time(NULL);
                    const char *iface = dbus_message_get_interface(m);
                    const char *member = dbus_message_get_member(m);
                    if (sig_count <= 30) {
                        fprintf(stderr, "sig iface=%s member=%s\n", iface ? iface : "?", member ? member : "?");
                        fflush(stderr);
                    }
                    if (dbus_message_is_signal(m, "com.yuantel.tbox.mcu", "comdata_mcutohal")) {
                        comdata_count++;
                        DBusMessageIter it, arr;
                        int arg_type = dbus_message_iter_init(m, &it)
                            ? dbus_message_iter_get_arg_type(&it) : 0;
                        int elem_type = 0;
                        if (arg_type == DBUS_TYPE_ARRAY) {
                            dbus_message_iter_recurse(&it, &arr);
                            elem_type = dbus_message_iter_get_arg_type(&arr);
                        }
                        int skip_printed = (++comdata_seen <= 20);
                        if (arg_type != DBUS_TYPE_ARRAY || elem_type != DBUS_TYPE_BYTE) {
                            /* 非目标帧：只写 stderr 诊断，不写 state（避免覆盖已显示的有效值）。 */
                            if (skip_printed) {
                                int bad = arg_type != DBUS_TYPE_ARRAY ? arg_type : elem_type;
                                fprintf(stderr, "comdata-skip bad-argtype=%c\n", bad ? (char)bad : '?');
                                fflush(stderr);
                            }
                        } else {
                            const unsigned char *data=NULL; int n=0;
                            dbus_message_iter_get_fixed_array(&arr, &data, &n);
                            if (data == NULL) {
                                if (skip_printed) {
                                    fprintf(stderr, "comdata-skip bad-argtype=NULL\n");
                                    fflush(stderr);
                                }
                            } else {
                                /* 真车 24 10 是 mcu-service 给 class 0x24 帧拼头后的直出帧；
                                   24 06 兼容，两者布局一致：油温固定 array[12]，1B 原始值、无缩放/偏移。 */
                                int hit = n >= 13 && data[0] == 0x24 && (data[1] == 0x10 || data[1] == 0x06);
                                int h0 = n > 0 ? data[0] : 0;
                                int h1 = n > 1 ? data[1] : 0;
                                if (skip_printed) {
                                    if (hit) {
                                        fprintf(stderr, "comdata n=%d head=%02x%02x hdr=%02x%02x\n",
                                                n, h0, h1, data[0], data[1]);
                                    } else {
                                        fprintf(stderr, "comdata-skip n=%d head=%02x%02x\n", n, h0, h1);
                                    }
                                    fflush(stderr);
                                }
                                if (hit) {
                                    /* ok=1 时 len 写真实帧长，msg 记录实际命中的帧头；
                                       hex= 写整条 ay 数组（上限 64B），供 UI 展示同帧相邻字节。 */
                                    char msg[48];
                                    snprintf(msg, sizeof(msg), "oil hdr=%02x%02x", data[0], data[1]);
                                    write_state_frame(out, data[12], n, 1, data, n, msg);
                                    if (!first_frame_logged) {
                                        char hex[2 * 64 + 1];
                                        hex_encode(hex, sizeof(hex), data, n, 64);
                                        fprintf(stderr, "first-frame n=%d hex=%.200s\n", n, hex);
                                        fflush(stderr);
                                        first_frame_logged = 1;
                                    }
                                }
                                /* 非目标帧（长度不足/帧头不匹配）到此丢弃：不写 state，
                                   只在上面的 stderr 诊断里留痕。 */
                            }
                        }
                    } else if (iface == NULL || strcmp(iface, "org.freedesktop.DBus") != 0) {
                        /* 非 comdata 的普通信号：只写 stderr（最多每 2 秒一条），
                           不写 state——state 只由 connected mcu=… 与有效油温帧更新。 */
                        time_t now = time(NULL);
                        if (now - last_diag_state >= 2) {
                            fprintf(stderr, "signals sigs=%d last=%s.%s\n",
                                    sig_count, iface ? iface : "?", member ? member : "?");
                            fflush(stderr);
                            last_diag_state = now;
                        }
                    }
                }
                dbus_message_unref(m);
            }
            if (need_mcu_recheck) {
                need_mcu_recheck = 0;
                int now_up = bus_has_name(c, "com.yuantel.tbox.mcu");
                if (now_up != mcu_up) {
                    mcu_up = now_up;
                    write_state(out, 0, 0, 0, mcu_up ? "connected mcu=1" : "connected mcu=0");
                }
            }
            time_t now = time(NULL);
            if (now - last_sig_at >= 10) {
                fprintf(stderr, "no-signal 10s\n");
                fflush(stderr);
                last_sig_at = now; /* 每 10 秒最多一条 */
            }
        }
        write_state(out,0,0,0,"disconnected");
        dbus_connection_close(c); dbus_connection_unref(c);
        sleep(1);
    }
}
