# Update server

The app asks this server for new versions, see [Updates](../README.md#updates). It is an ordinary web server that offers a
folder with `update.json` and the APKs. The [Caddyfile](Caddyfile) sets up [Caddy](https://caddyserver.com), which also
takes care of HTTPS. It keeps no log of visitors.

## Set it up

You need a Linux server with ports 80 and 443 open, and a domain such as `updates.example.com` that points to it. Choose
one you will keep: installed apps only know the address they were built with.

1. [Install Caddy](https://caddyserver.com/docs/install) and `rsync` on the server.
2. Create the folder, owned by the user who uploads the updates:

   ```sh
   sudo install -d -o "$USER" /srv/updates/xvplayer
   ```

3. Put your domain in the `Caddyfile`, and copy it to `/etc/caddy/Caddyfile`. If Caddy already serves something else
   there, add the text to the end instead. Then run `sudo systemctl reload caddy`.
4. Set the address in `gradle.properties` of this project:

   ```properties
   updateUrl=https://updates.example.com/xvplayer/update.json
   ```

## Publish a version

```sh
tools/release.sh
tools/publish.py user@updates.example.com:/srv/updates/xvplayer
```

Test the APKs in between. `publish.py` uploads exactly those files over SSH, with `update.json` last, and then checks that
the server offers them. It refuses to replace a version with an older one, or with other files for the same version.

To withdraw a version, delete `update.json` on the server. Phones that already have the version keep it, because Android
doesn't install older versions over newer ones. Publish a fixed version with a higher number for them.
