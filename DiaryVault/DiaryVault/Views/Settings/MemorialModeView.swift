import SwiftUI
import FirebaseAuth

/// Settings → Memorial Mode: explain → phrase confirm → login-phone OTP → cooling / active.
struct MemorialModeView: View {
    @EnvironmentObject private var localization: LocalizationManager
    @EnvironmentObject private var account: AccountSession
    @EnvironmentObject private var subscriptions: SubscriptionStore
    @EnvironmentObject private var memorial: MemorialModeStore

    @State private var showPaywall = false
    @State private var step: Step = .overview
    @State private var confirmPhrase = ""
    @State private var otpCode = ""
    @State private var otpSession: SMSCodeSession?
    @State private var busy = false
    @State private var errorText: String?
    @State private var tick = Date()

    private enum Step {
        case overview
        case confirmPhrase
        case otp
    }

    private var isPaid: Bool {
        subscriptions.tier >= .authorPlus
    }

    private var phoneE164: String? {
        account.phoneE164
            ?? AuthPhoneFallback.currentPhoneNumber()
    }

    var body: some View {
        ZStack {
            VaultBackground()
            ScrollView {
                VStack(alignment: .leading, spacing: 20) {
                    statusCard
                    switch memorial.status {
                    case .none:
                        activateFlow
                    case .cooling:
                        coolingCard
                    case .active:
                        activeCard
                    }
                    if let errorText {
                        Text(errorText)
                            .font(.system(size: 14))
                            .foregroundStyle(Color.red.opacity(0.9))
                    }
                }
                .padding(20)
                .padding(.bottom, 40)
            }
        }
        .navigationTitle(localization.text("memorial.title"))
        .navigationBarTitleDisplayMode(.inline)
        .task {
            await memorial.refresh(uid: account.firebaseAuthUID)
        }
        .onReceive(Timer.publish(every: 30, on: .main, in: .common).autoconnect()) { date in
            tick = date
            Task {
                if memorial.isCooling {
                    await memorial.refresh(uid: account.firebaseAuthUID)
                }
            }
        }
        .sheet(isPresented: $showPaywall) {
            PaywallView()
                .environmentObject(localization)
                .environmentObject(subscriptions)
        }
        .disabled(busy || memorial.isBusy)
    }

    private var statusCard: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(statusLabel)
                .font(.system(size: 17, weight: .semibold, design: .serif))
                .foregroundStyle(VaultTheme.ink)
            Text(localization.text("memorial.intro"))
                .font(.system(size: 15))
                .foregroundStyle(VaultTheme.inkMuted)
                .fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private var statusLabel: String {
        switch memorial.status {
        case .none: return localization.text("memorial.status.none")
        case .cooling: return localization.text("memorial.status.cooling")
        case .active: return localization.text("memorial.status.active")
        }
    }

    @ViewBuilder
    private var activateFlow: some View {
        if !account.hasLiveFirebaseAuth || phoneE164 == nil {
            Text(localization.text("memorial.needPhone"))
                .font(.system(size: 15))
                .foregroundStyle(VaultTheme.inkMuted)
        } else if !isPaid {
            VStack(alignment: .leading, spacing: 12) {
                Text(localization.text("memorial.paywall.body"))
                    .font(.system(size: 15))
                    .foregroundStyle(VaultTheme.inkMuted)
                Button {
                    showPaywall = true
                } label: {
                    // White on seal — cream paper washes out on burgundy (Android Settings parity).
                    Text(localization.text("memorial.paywall.cta"))
                        .font(.system(size: 16, weight: .semibold))
                        .foregroundStyle(Color.white)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 12)
                        .background(VaultTheme.seal)
                        .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                }
                .buttonStyle(.plain)
            }
        } else {
            switch step {
            case .overview:
                consequences
                Button {
                    step = .confirmPhrase
                    errorText = nil
                } label: {
                    Text(localization.text("memorial.continue"))
                        .font(.system(size: 16, weight: .semibold))
                        .foregroundStyle(Color.white)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 12)
                        .background(VaultTheme.seal)
                        .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                }
                .buttonStyle(.plain)
            case .confirmPhrase:
                consequences
                Text(localization.text("memorial.confirm.prompt"))
                    .font(.system(size: 14))
                    .foregroundStyle(VaultTheme.inkMuted)
                TextField(MemorialConfig.confirmPhrase, text: $confirmPhrase)
                    .textInputAutocapitalization(.characters)
                    .autocorrectionDisabled()
                    .padding(12)
                    .background(Color.white.opacity(0.7))
                    .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                Button {
                    Task { await beginOtp() }
                } label: {
                    Text(localization.text("memorial.confirm.sendOtp"))
                        .font(.system(size: 16, weight: .semibold))
                        .foregroundStyle(Color.white)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 12)
                        .background(VaultTheme.seal)
                        .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                }
                .buttonStyle(.plain)
                .disabled(confirmPhrase.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
                    != MemorialConfig.confirmPhrase)
            case .otp:
                Text(localization.text("memorial.otp.body"))
                    .font(.system(size: 15))
                    .foregroundStyle(VaultTheme.inkMuted)
                if let phone = phoneE164 {
                    Text(PhoneNumberNormalizer.maskedDisplay(phone))
                        .font(.system(size: 14, design: .monospaced))
                        .foregroundStyle(VaultTheme.ink)
                }
                TextField(localization.text("auth.otp.placeholder"), text: $otpCode)
                    .keyboardType(.numberPad)
                    .padding(12)
                    .background(Color.white.opacity(0.7))
                    .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                Button {
                    Task { await verifyOtpAndActivate() }
                } label: {
                    Text(localization.text("memorial.otp.verify"))
                        .font(.system(size: 16, weight: .semibold))
                        .foregroundStyle(Color.white)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 12)
                        .background(VaultTheme.seal)
                        .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                }
                .buttonStyle(.plain)
            }
        }
    }

    private var consequences: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(localization.text("memorial.consequences.title"))
                .font(.system(size: 16, weight: .semibold))
                .foregroundStyle(VaultTheme.ink)
            bullet(localization.text("memorial.consequences.cooling"))
            bullet(localization.text("memorial.consequences.vault"))
            bullet(localization.text("memorial.consequences.mirror"))
            bullet(localization.text("memorial.consequences.irreversible"))
        }
    }

    private func bullet(_ text: String) -> some View {
        HStack(alignment: .top, spacing: 8) {
            Text("•")
                .foregroundStyle(VaultTheme.seal)
            Text(text)
                .font(.system(size: 14))
                .foregroundStyle(VaultTheme.inkMuted)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    private var coolingCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(countdownLabel)
                .font(.system(size: 15, weight: .medium))
                .foregroundStyle(VaultTheme.ink)
                .id(tick)
            Text(localization.text("memorial.cooling.body"))
                .font(.system(size: 14))
                .foregroundStyle(VaultTheme.inkMuted)
            Button(role: .destructive) {
                Task { await cancelCooling() }
            } label: {
                Text(localization.text("memorial.cooling.cancel"))
                    .font(.system(size: 16, weight: .semibold))
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 12)
            }
            .buttonStyle(.bordered)
        }
    }

    private var activeCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(localization.text("memorial.active.body"))
                .font(.system(size: 15))
                .foregroundStyle(VaultTheme.inkMuted)
                .fixedSize(horizontal: false, vertical: true)
            Text(localization.text("memorial.active.noReverse"))
                .font(.system(size: 13))
                .foregroundStyle(VaultTheme.inkMuted)
        }
    }

    private var countdownLabel: String {
        guard let remaining = memorial.coolingRemaining else {
            return localization.text("memorial.cooling.countdown.unknown")
        }
        let hours = Int(remaining) / 3600
        let minutes = (Int(remaining) % 3600) / 60
        return String(
            format: localization.text("memorial.cooling.countdown"),
            hours,
            minutes
        )
    }

    private func beginOtp() async {
        guard confirmPhrase.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
            == MemorialConfig.confirmPhrase else { return }
        guard let phone = phoneE164 else {
            errorText = localization.text("memorial.needPhone")
            return
        }
        busy = true
        errorText = nil
        defer { busy = false }
        do {
            let session = try await SMSAuthProviderFactory.make().sendCode(toPhoneE164: phone)
            otpSession = session
            step = .otp
        } catch {
            errorText = error.localizedDescription
        }
    }

    private func verifyOtpAndActivate() async {
        guard let session = otpSession else {
            errorText = localization.text("auth.otp.error")
            return
        }
        busy = true
        errorText = nil
        defer { busy = false }
        do {
            _ = try await SMSAuthProviderFactory.make().verify(
                code: otpCode,
                session: session
            )
            try await memorial.activateAfterOtpVerified()
            otpCode = ""
            otpSession = nil
            step = .overview
        } catch {
            errorText = error.localizedDescription
        }
    }

    private func cancelCooling() async {
        busy = true
        errorText = nil
        defer { busy = false }
        do {
            try await memorial.cancelCooling()
        } catch {
            errorText = error.localizedDescription
        }
    }
}

/// Prefer Auth.currentUser.phoneNumber when session prefs are stale.
private enum AuthPhoneFallback {
    static func currentPhoneNumber() -> String? {
        FirebaseBootstrap.configureIfNeeded()
        return Auth.auth().currentUser?.phoneNumber
    }
}
