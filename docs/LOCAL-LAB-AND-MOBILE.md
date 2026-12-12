# ASAA Cloud — Laptop Lab and Mobile Access

## Intended use

One Windows laptop can host the ASAA Cloud development control plane, its local databases and supporting containers, and the separate ASAA project working directories. Android phones can access the cloud console/API over the same trusted Wi-Fi network.

This is a development and internal demonstration lab. It is not a production cloud, public hosting environment, durable backup target, or safe place for customer workloads.

## Suggested topology

- Windows host: source checkouts, VS Code, Android Studio, Docker Desktop or a supported Docker Engine, WSL2/Linux development environment.
- Local cloud stack: web console, Java API, PostgreSQL, and later selected supporting services.
- Existing project checkouts: remain in their own repositories and directories; integrate through documented APIs, webhooks, or CI rather than copying their source into the cloud repository.
- Android devices: browser/PWA initially; dedicated React Native Android client and APK in a later milestone.

## Same-Wi-Fi access

1. Start the cloud stack on the laptop.
2. Find the laptop's private IPv4 address on the Wi-Fi adapter (for example, use `ipconfig` in Windows and inspect the Wi-Fi adapter's IPv4 Address).
3. Set the Compose host bind address to `0.0.0.0` only for trusted-LAN testing, using `ASAA_CLOUD_BIND_ADDRESS=0.0.0.0` in a local `.env` file. Keep `.env` out of Git.
4. Recreate the stack with `docker compose up --build -d`.
5. Permit inbound TCP port 8080 only on the Windows Private network profile and only as needed. Do not create a Public-profile or router port-forwarding rule.
6. On a phone connected to the same Wi-Fi, open `http://LAPTOP_IPV4:8080`, replacing the placeholder with the actual laptop IPv4 address.
7. If it fails, check that both devices are on the same non-guest Wi-Fi, client isolation is disabled, the laptop IP has not changed, Docker is running, and the firewall rule is scoped to the Private profile.

The current API has no user authentication. Only use the LAN preview on a trusted private network and do not put secrets or personal data into it. Return the bind address to localhost after testing by removing the override or setting it to `127.0.0.1`.

## Current mobile status

There is no ASAA Cloud APK in this repository yet. The current dashboard is a responsive web application served by the Java application. It can be previewed on a phone browser over Wi-Fi.

A future dedicated Android app will be built from a React Native + TypeScript client. Its API base URL must be configurable for development, so the same APK can connect to a laptop LAN address during testing and to a secured remote endpoint in a future release.

## APK build and installation plan

When the mobile client exists:
1. Build a debug APK from the Android project using the Gradle wrapper (for example, `gradlew.bat assembleDebug` on Windows).
2. Find the generated APK under the Android app module's `build/outputs/apk/debug/` directory.
3. Transfer the APK to the phone (USB, local file transfer, or messaging app), then open it and approve installation if Android asks. Only install APKs built from the trusted ASAA Cloud repository.
4. Configure the app's development API URL to `http://LAPTOP_IPV4:8080` while both devices are on the same Wi-Fi.
5. Ensure the laptop and cloud stack remain powered on and connected. The phone cannot reach the laptop-hosted cloud while the laptop is asleep, shut down, disconnected, or its IP/port changes.

For a production/release APK, use a signed release build, secure HTTPS endpoint, production identity controls, and controlled signing-key storage. Never distribute a debug APK as a production release.

## Laptop resource limits

The laptop is a shared development host. Running all project builds, databases, containers, Android Studio, emulators, and cloud workloads at once can exhaust RAM, CPU, disk, or thermal capacity. Start only the services required for the current task; use resource limits and monitoring; keep independent backups outside the laptop. Avoid running customer-facing workloads on this single-machine lab.

## Separation and protection of existing projects

ASAA Cloud may manage integrations and CI status for other ASAA projects, but it must not absorb, rewrite, or modify their source repositories. Each project retains its own repository, branches, build pipeline, tests, release process, and ownership. Cloud integration begins read-only and requires explicit scoped permissions for any later actions.
