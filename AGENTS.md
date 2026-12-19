# AGENTS.md - Android Development Guidelines & Agent Instructions

## 1. Project Overview & Core Tech Stack
This document defines the architectural, stylistic, and operational standards for AI coding agents working on this Android application. 
* **Language:** Kotlin (latest stable minor release)
* **UI Framework:** Jetpack Compose (BOM aligned to latest stable minor release)
* **Design System:** Material Design 3 (M3) **Expressive**
* **Architecture:** Unidirectional Data Flow (UDF) / MVVM / Clean Architecture principles
* **Build System:** Gradle (Kotlin DSL `.gradle.kts`) with Version Catalogs (`libs.versions.toml`)
* **CI/CD:** GitHub Actions

---

## 2. Environment & Dependency Management
### Version Parity & Updates
* **Latest Minor Releases:** Always target the latest stable minor releases for Android Gradle Plugin (AGP), Kotlin, Compose BOM, Jetpack libraries, and Gradle wrapper, provided they remain compatible with each other.
* **Local vs. CI Parity (CRITICAL):** The local Windows development environment and the GitHub Actions CI environment **must mirror each other** (JDK version — typically JDK 21 or 17 per the repo's workflow — Android SDK Build-Tools, Compile SDK, and Gradle version).
  * If a discrepancy causes a build or test failure, **prioritize aligning the local environment configuration** (e.g., `gradle-wrapper.properties`, `libs.versions.toml`, `JAVA_HOME`) to match CI.
  * If the local environment uses newer, valid tooling that CI lacks, **update the GitHub Actions workflow YAML** to match the local setup.

### Local Windows Development Environment
* **OS Context:** You are operating in a Windows environment. Use PowerShell/CMD-compatible commands (e.g., `.\gradlew.bat` instead of `./gradlew`).
* **Tooling:** Utilize the locally installed Android Studio SDKs, JDK (Android Studio's embedded JBR), and platform tools.
* **Gradle Wrapper:** Ensure `gradlew`, `gradlew.bat`, and `gradle/wrapper/` remain committed and executable (`chmod +x ./gradlew` is executed on Linux CI runners).
* **Pre-Commit Verification:** **NEVER** commit or push code without first running local unit tests and verification checks via Gradle:
  ```powershell
  .\gradlew.bat :app:testDebugUnitTest lintDebug
  ```

---

## 3. CI/CD & GitHub Actions Protocol
### Build Signing & Repository Secrets
All release builds (`assembleRelease` and `bundleRelease`) in GitHub Actions share a standardized signing configuration using **three required repository secrets**:
1. `RELEASE_KEYSTORE_BASE64` (Base64-encoded `.jks` keystore containing key alias `upload`)
2. `STORE_PASSWORD`
3. `KEY_PASSWORD`

* **Gradle `signingConfigs` Contract:** Ensure `app/build.gradle.kts` reads signing credentials from environment variables (`KEYSTORE_PATH`, `STORE_PASSWORD`, `KEY_PASSWORD`) with `keyAlias = "upload"`. Never hardcode credentials or alter these secret names.
* **Debug Keystore:** Debug builds (`assembleDebug`) must remain debug-signed (using `debug.keystore` / `debug.keystore.base64` if present) and must never share the release upload certificate.
* **Optional API Secrets:** If the app uses `secrets-gradle-plugin` or `.env` files during CI builds, ensure `.env` and `*.jks` remain in `.gitignore` so temporary CI files are never committed.

### Automated Versioning & `[skip ci]` Rules
* **Semantic Versioning:** Workflows automatically compute or bump semantic versions (`MAJOR.MINOR.PATCH` and `versionCode`) via `version.properties`, Git tags (`v*.*.*`), or Gradle properties (`-PappVersionName` / `VERSION_NAME` / `VERSION_CODE`). Preserve whichever mechanism is configured in `app/build.gradle.kts` and `.github/workflows/`.
* **Bot Commits:** When CI bumps `version.properties`, it commits with `[skip ci]` in the commit message. Do not strip `[skip ci]` checks from workflows, as doing so will trigger infinite CI loops.

### Post-Push Monitoring Loop (MANDATORY)
Whenever you commit and push changes to the remote repository:
1. **Watch the Action:** Immediately monitor the triggered GitHub Actions run (`gh run watch` or via GitHub API/CLI).
2. **Diagnose Failures:** If the workflow fails at any step (unit tests, debug/release assembly, APK signature verification, or `aapt2` debuggable checks), immediately inspect the failed logs (`gh run view --log-failed`).
3. **Self-Heal:** Resolve the underlying code, Gradle configuration, or environment parity issue locally, verify with `.\gradlew.bat :app:testDebugUnitTest`, commit, push, and **re-watch the new run** until all jobs pass completely.

---

## 4. Architecture & Code Organization
### Separation of Concerns
* **Strict Logic/UI Split:** Keep business logic, state transformations, and data fetching completely out of `@Composable` functions.
* **State Hoisting:** Screen-level Composables should observe a single immutable `UiState` data class from a `ViewModel` and pass state down + lambdas up to stateless UI components.
* **No God Files:** Avoid monolithic files with deeply nested, complex views. Break UI down into small, single-responsibility, modular Composables organized by feature and reusable component packages (e.g., `ui/components/`, `ui/theme/`, `feature/<name>/`).

### Modularity & Reusability
* **Atomic Design:** Favor simple, well-composed molecules over complex custom one-off widgets.
* **Reusability First:** Before creating a new UI component, check `ui/components/` to see if an existing molecule can be reused or extended via parameters/slots.
* **Previews:** Include lightweight `@Preview` functions (using M3 theme wrappers) for reusable UI components to ensure visual verifiability.

---

## 5. UI/UX & Material Design 3 Expressive Guidelines
### Design Language Philosophy
* **Intentional Expressiveness:** Leverage Material 3 Expressive components, dynamic motion, and typography hierarchy to make the app feel responsive and alive, **without** visual clutter.
* **Restraint with Color & Shape:** Do **not** introduce random accent colors, arbitrary corner radii, or bespoke shapes unless there is a clear functional or semantic reason. Stick strictly to the defined `MaterialTheme.colorScheme` and `MaterialTheme.shapes`.
* **Established Conventions:** Use standard Material 3 navigation patterns, cards, lists, sheets, and dialogs. Prefer familiar, accessible UX patterns over experimental layouts.

### Exact M3 Specs & Token Sources
The standards are strictly defined — they are just tucked away in the **Specs** and **Color Roles** tabs on the official M3 site rather than in the marketing overview.
* **Color Roles & Surfaces:** `m3.material.io/styles/color/roles` — Defines exactly which surface tone goes where, pairing rules (`on-*` colors), and contrast guarantees.
* **Component Specs (Buttons, Cards, etc.):** Every component page on `m3.material.io/components` has a **Specs** tab (e.g., `m3.material.io/components/buttons/specs`) with exact token mappings (e.g., `md.comp.filled-button.container.color`).
* **Compose Implementation:** [developer.android.com/develop/ui/compose/designsystems/material3](https://developer.android.com/develop/ui/compose/designsystems/material3) — Maps those M3 tokens directly to `MaterialTheme.colorScheme`.
* **Figma M3 Design Kit:** The quickest way to inspect exact token assignments visually by clicking into any standard component.

### M3 Surface & Button Color Role Cheat Sheet
| Element | Standard Color Role | Notes |
|---|---|---|
| App Background | `surface` | The base canvas (replaces the old `background` role) |
| Cards / Grouped Lists | `surfaceContainerLow` to `surfaceContainerHigh` | Replaces elevation overlays (+1 to +5). Use Low for standard cards on a surface, Lowest for bright contrast (like white cards in light mode), and High/Highest for dialogs, sheets, or active states. |
| Nav Bars / Top App Bar | `surfaceContainer` | Separates chrome from the surface scrolling body |
| Primary CTA Button | `primary` (with `onPrimary` text) | Filled button; limit to one per view |
| Secondary / Tonal Button | `secondaryContainer` (`onSecondaryContainer`) | Filled tonal button for medium emphasis |
| Outlined / Text Button | `outline` / `primary` text | Lowest emphasis actions |

*Note:* M3 Expressive expands shape morphing, motion, and typography freedom, which makes it look wild, but the underlying surface container and button color token rules remain strict.

### Layout Consistency
* **Unified Screen Headers:** **All screens must share the same basic header layout** (e.g., a standardized `AppTopBar` composable utilizing `TopAppBar` / `CenterAlignedTopAppBar` with consistent padding, title typography, and navigation/action icon placement) unless a specific feature explicitly requires a different pattern (such as a full-screen media viewer or collapsible search bar).
* **Alignment & Spacing:** Enforce consistent screen margins (e.g., `16.dp` horizontal padding) and standard spacing tokens across all views.

### Iconography
* **Official Sources Only:** Never draw custom `Canvas` paths or hand-write raw SVG `ImageVector` code for standard UI icons.
* **Approved Libraries:** Import icons exclusively from:
  1. Official Google Material Icons (`androidx.compose.material.icons.*` - Rounded or Outlined variants preferred for M3 Expressive).
  2. Pictogrammers Material Design Icons (via official vector drawable imports or vetted MDI Compose libraries).

---

## 6. Testing Standards
* **Coverage:** Every new `ViewModel`, repository, use case, and complex state reducer must include comprehensive JUnit unit tests.
* **Compose UI Tests:** Write Compose UI tests (`createComposeRule()`) for critical user flows and reusable interactive components.
* **Determinism:** Ensure tests do not rely on real network calls, system clocks, or unmocked Android framework dependencies so they execute reliably both on local Windows machines (`.\gradlew.bat :app:testDebugUnitTest`) and headless Linux GitHub Action runners (`./gradlew :app:testDebugUnitTest`).

---

## 7. Agent Execution Checklist
Before concluding any task, verify:
- [ ] All code follows Kotlin idioms and separates ViewModel logic from Compose UI.
- [ ] UI components are modular, use M3 Expressive conventions, share the standard screen header, and use official icons.
- [ ] Colors follow the exact M3 color-role mappings in section 5 (`surface` background, `surfaceContainer*` for chrome/cards, `primary`/`secondaryContainer`/`outline` for buttons).
- [ ] Gradle `signingConfigs` (`KEYSTORE_PATH`, `STORE_PASSWORD`, `KEY_PASSWORD`, alias `upload`) and versioning hooks remain intact.
- [ ] `libs.versions.toml` and build configurations align between local Windows and GitHub Actions.
- [ ] Local unit tests (`.\gradlew.bat :app:testDebugUnitTest`) pass on Windows.
- [ ] Changes are committed, pushed, and the corresponding GitHub Actions workflow has been monitored to a **green/passing** state.
