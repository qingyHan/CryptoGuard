FROM nginx/nginx-unprivileged:1.31.10-alpine-slim@sha256:fb5a2e7312fbeb24915eae41ed734b0ad0dcb1d58c25fd02087a09f548905c7c AS nginx-runtime
USER root
RUN apk add --no-cache \
    busybox=1.37.0-r32 busybox-binsh=1.37.0-r32 ssl_client=1.37.0-r32 \
    libcrypto3=3.5.10-r0 libssl3=3.5.10-r0 zlib=1.4-r0

FROM scratch
COPY --from=nginx-runtime / /
ENV PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \
    NGINX_VERSION=1.31.10 PKG_RELEASE=1 DYNPKG_RELEASE=1
COPY nginx/default.conf /etc/nginx/conf.d/default.conf
COPY dist /usr/share/nginx/html
USER 101
EXPOSE 8080
STOPSIGNAL SIGQUIT
ENTRYPOINT ["/docker-entrypoint.sh"]
CMD ["nginx", "-g", "daemon off;"]
