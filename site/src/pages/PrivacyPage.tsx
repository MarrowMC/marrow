export function PrivacyPage() {
  return (
    <div className="cat-shell">
      <article className="cat-page dl-page privacy-page">
        <header className="dl-head">
          <h1 className="cat-title">Privacy</h1>
          <p className="cat-sub">Last updated December 29, 2026</p>
        </header>

        <div className="privacy-body">
          <p>
            Marrow and Marrow Launcher do not sell personal data, run ads, or track you across the
            web. We use no tracking cookies, no third-party analytics scripts, and no client-side
            telemetry or persistent device IDs in the mod loader or launcher. Both are open source
            under the MIT license on{" "}
            <a href="https://github.com/MarrowMC" target="_blank" rel="noopener noreferrer">
              GitHub
            </a>
            .
          </p>

          <section aria-labelledby="priv-signin">
            <h2 id="priv-signin">Microsoft and Minecraft sign-in</h2>
            <p>
              When you sign in to Marrow Launcher, your device connects directly to Microsoft, Xbox
              Live, and Minecraft Services. It requests only <code>XboxLive.signin</code> and{" "}
              <code>offline_access</code> (no Microsoft Graph, email, or file permissions) to verify
              Minecraft: Java Edition ownership, load your profile, and apply skin or cape changes
              you request.
            </p>
            <p>
              Sign-in tokens are stored only in your operating system&apos;s keychain (Windows
              Credential Manager, macOS Keychain, or Linux Secret Service), never in plaintext files,
              and are never sent to Marrow servers. Non-secret profile details (username, UUID, and
              skin) stay on your device. You can revoke access anytime in your{" "}
              <a
                href="https://account.live.com/consent/Manage"
                target="_blank"
                rel="noopener noreferrer"
              >
                Microsoft account permissions
              </a>
              .
            </p>
          </section>

          <section aria-labelledby="priv-local">
            <h2 id="priv-local">Local files</h2>
            <p>
              Your packs, settings, and downloaded files stay on your device. Marrow Launcher may
              read folders you add, standard local development folders to list mods you are
              building, your Downloads folder for <code>*.marrow*.png</code> share cards when you
              open Import, and existing Minecraft or launcher folders read-only to reuse verified
              game assets or copy worlds you select. None of those files are uploaded to us.
            </p>
          </section>

          <section aria-labelledby="priv-updates">
            <h2 id="priv-updates">Website, registry, and update checks</h2>
            <p>
              This website stores only local browser preferences (such as theme and collapsed
              sections) and sets no tracking cookies. Release builds of Marrow Launcher fetch the
              public mod registry from <code>marrowmc.com</code> and check{" "}
              <code>update.marrowmc.com</code> every 15 minutes for signed updates (disable with{" "}
              <code>MARROW_DISABLE_UPDATES=1</code>). No account details or device IDs are sent.
            </p>
            <p>
              To count aggregate daily and monthly active checks and downloads without tracking
              individuals, the update server hashes the request IP address (IPv6 shortened to{" "}
              <code>/64</code>) with your OS, architecture, and separate random salts that rotate
              and are deleted every UTC day and every UTC month, alongside the launcher version and
              channel. Raw IP addresses are never stored, and hashes cannot be linked past their
              UTC day or month.
            </p>
          </section>

          <section aria-labelledby="priv-third">
            <h2 id="priv-third">Hosting, downloads, and mods</h2>
            <p>
              <code>marrowmc.com</code> and <code>update.marrowmc.com</code> run on Cloudflare,
              which processes standard network request metadata to deliver content and block abuse.
              Game files, Java runtimes, and mod downloads are fetched directly from
              Mojang/Microsoft, Eclipse Adoptium, GitHub, Codeberg, or GitLab under their own
              privacy policies.
            </p>
            <p>
              Mods run with no operating-system permissions by default. Third-party mods that you
              explicitly approve for network or filesystem access are governed by their own code and
              policies.
            </p>
          </section>

          <section aria-labelledby="priv-contact">
            <h2 id="priv-contact">Children, contact, and changes</h2>
            <p>
              We do not knowingly collect personal information from children; Microsoft handles
              account and family consent during sign-in. If you email us or open a GitHub issue, we
              receive only what you choose to send.
            </p>
            <p>
              Questions or requests: <a href="mailto:hello@marrowmc.com">hello@marrowmc.com</a>. We
              post any changes to this statement on this page with an updated date.
            </p>
          </section>
        </div>
      </article>
    </div>
  );
}
