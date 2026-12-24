FROM alpine:3.23
RUN apk add --no-cache openssh-server && mkdir -p /run/sshd && passwd -d root
CMD ["sleep", "infinity"]
