import SwiftUI

struct AuthGateView: View {
    @EnvironmentObject private var localization: LocalizationManager

    @State private var appeared = false

    var body: some View {
        ZStack {
            VaultBackground()

            ScrollView {
                VStack(alignment: .leading, spacing: 28) {
                    Spacer().frame(height: 36)

                    Text(localization.text("brand.name"))
                        .font(.system(size: 36, weight: .semibold, design: .serif))
                        .foregroundStyle(VaultTheme.ink)
                        .opacity(appeared ? 1 : 0)
                        .offset(y: appeared ? 0 : 10)

                    Text(localization.text("auth.headline"))
                        .font(.system(size: 22, weight: .regular, design: .serif))
                        .foregroundStyle(VaultTheme.ink)
                        .fixedSize(horizontal: false, vertical: true)
                        .padding(.top, 4)

                    // Brand → headline → phone fields (no SMS-backend / local-session debug chrome).
                    PhoneOTPLoginForm(chrome: .gate)
                        .padding(.top, 8)

                    HStack(spacing: 12) {
                        Rectangle()
                            .fill(VaultTheme.line)
                            .frame(height: 1)
                        Text(localization.text("auth.apple.or"))
                            .font(.system(size: 13, weight: .medium))
                            .foregroundStyle(VaultTheme.inkMuted)
                        Rectangle()
                            .fill(VaultTheme.line)
                            .frame(height: 1)
                    }
                    .padding(.top, 8)
                    .padding(.bottom, 4)
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(localization.text("auth.apple.or"))

                    AppleSignInBackupView(chrome: .gate)

                    Spacer().frame(height: 48)
                }
                .padding(.horizontal, 28)
                .frame(maxWidth: .infinity, alignment: .leading)
                .contentShape(Rectangle())
                // UIKit any-tap only — SwiftUI simultaneous TapGesture can steal Button hits.
                .resignKeyboardOnAnyTap()
            }
            .scrollDismissesKeyboard(.immediately)
        }
        .onAppear {
            withAnimation(.easeOut(duration: 0.7)) { appeared = true }
        }
    }
}
