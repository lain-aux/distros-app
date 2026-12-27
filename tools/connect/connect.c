/* Connects to a unix socket and says what happened, for the one check that
 * decides whether the desktop can reach the VirGL server: connecting to a unix
 * socket needs write permission on the socket file, and a client that cannot
 * connect fails much later, in mesa, with an error that does not name the
 * permission. Prints "connect ok" or "connect refused errno=N (strerror)". */
#include <errno.h>
#include <stdio.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>

int main(int argc, char **argv) {
  if (argc != 2) {
    fprintf(stderr, "usage: %s <socket-path>\n", argv[0]);
    return 2;
  }
  struct sockaddr_un un;
  memset(&un, 0, sizeof(un));
  un.sun_family = AF_UNIX;
  if (strlen(argv[1]) >= sizeof(un.sun_path)) {
    printf("connect refused errno=%d (%s)\n", ENAMETOOLONG, strerror(ENAMETOOLONG));
    return 1;
  }
  strcpy(un.sun_path, argv[1]);
  int fd = socket(AF_UNIX, SOCK_STREAM, 0);
  if (fd < 0) {
    printf("connect refused errno=%d (%s)\n", errno, strerror(errno));
    return 1;
  }
  if (connect(fd, (struct sockaddr *)&un, sizeof(un)) < 0) {
    int e = errno;
    printf("connect refused errno=%d (%s)\n", e, strerror(e));
    return 1;
  }
  printf("connect ok\n");
  close(fd);
  return 0;
}
