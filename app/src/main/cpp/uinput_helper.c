#include <linux/uinput.h>
#include <linux/input.h>
#include <fcntl.h>
#include <unistd.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/time.h>

static int fd = -1;
static int down_state = 0;
static int max_x = 0, max_y = 0;

static void emit_event(int type, int code, int value) {
    struct input_event event;
    memset(&event, 0, sizeof(event));
    gettimeofday(&event.time, NULL);
    event.type = type;
    event.code = code;
    event.value = value;
    if (write(fd, &event, sizeof(event)) != (ssize_t)sizeof(event)) perror("uinput write");
}
static void sync_event(void) { emit_event(EV_SYN, SYN_REPORT, 0); }
static void send_coords(int x, int y) {
    if (x < 0) x = 0; if (x > max_x) x = max_x;
    if (y < 0) y = 0; if (y > max_y) y = max_y;
    emit_event(EV_ABS, ABS_X, x);
    emit_event(EV_ABS, ABS_Y, y);
    sync_event();
}
static void release_touch(void) {
    if (down_state) {
        emit_event(EV_KEY, BTN_TOUCH, 0);
        sync_event();
        down_state = 0;
    }
}
int main(int argc, char **argv) {
    if (argc < 3) return 2;
    max_x = atoi(argv[1]) - 1;
    max_y = atoi(argv[2]) - 1;
    if (max_x < 1 || max_y < 1) return 3;

    fd = open("/dev/uinput", O_WRONLY);
    if (fd < 0) { perror("open /dev/uinput"); return 4; }
    if (ioctl(fd, UI_SET_EVBIT, EV_KEY) < 0 ||
        ioctl(fd, UI_SET_KEYBIT, BTN_TOUCH) < 0 ||
        ioctl(fd, UI_SET_EVBIT, EV_ABS) < 0 ||
        ioctl(fd, UI_SET_ABSBIT, ABS_X) < 0 ||
        ioctl(fd, UI_SET_ABSBIT, ABS_Y) < 0 ||
        ioctl(fd, UI_SET_PROPBIT, INPUT_PROP_DIRECT) < 0) {
        perror("configure uinput"); close(fd); return 5;
    }

    struct uinput_user_dev dev;
    memset(&dev, 0, sizeof(dev));
    snprintf(dev.name, UINPUT_MAX_NAME_SIZE, "MATVT-Virtual-Touchscreen");
    dev.id.bustype = BUS_VIRTUAL;
    dev.id.vendor = 0x1;
    dev.id.product = 0x1;
    dev.id.version = 1;
    dev.absmin[ABS_X] = 0; dev.absmax[ABS_X] = max_x;
    dev.absmin[ABS_Y] = 0; dev.absmax[ABS_Y] = max_y;
    if (write(fd, &dev, sizeof(dev)) != (ssize_t)sizeof(dev)) {
        perror("write uinput device"); close(fd); return 6;
    }
    if (ioctl(fd, UI_DEV_CREATE) < 0) { perror("UI_DEV_CREATE"); close(fd); return 7; }
    puts("READY"); fflush(stdout);

    char line[128], command[16];
    int x = 0, y = 0;
    while (fgets(line, sizeof(line), stdin)) {
        int fields = sscanf(line, "%15s %d %d", command, &x, &y);
        if (fields < 1) continue;
        if (!strcmp(command, "tap") && fields == 3) {
            release_touch(); send_coords(x, y);
            emit_event(EV_KEY, BTN_TOUCH, 1); sync_event(); down_state = 1;
            usleep(50000); release_touch();
        } else if (!strcmp(command, "down") && fields == 3) {
            send_coords(x, y);
            if (!down_state) { emit_event(EV_KEY, BTN_TOUCH, 1); sync_event(); down_state = 1; }
        } else if (!strcmp(command, "move") && fields == 3) {
            if (down_state) send_coords(x, y);
        } else if (!strcmp(command, "up")) {
            release_touch();
        } else if (!strcmp(command, "quit")) {
            break;
        }
    }
    release_touch();
    ioctl(fd, UI_DEV_DESTROY);
    close(fd);
    return 0;
}
