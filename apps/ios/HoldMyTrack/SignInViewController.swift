import AuthenticationServices
import HoldMyTrackCore
import SafariServices
import UIKit

/// Sign in, the demo, and Google and Facebook, against the web's endpoints
/// (apps/docs/SPEC.md FR-1.1). The app checks only that both fields are filled; every
/// other rule is the server's, and its message is shown as sent. Apple, Google and Facebook show
/// only when the server reports them configured. Apple is the platform's own sheet, its
/// authorization code exchanged by the server; Google and Facebook run the server's own flow in
/// ASWebAuthenticationSession (decision D7 in apps/ios/docs/ARCHITECTURE.md §1), and so does
/// sign-up, the web's page, whose Turnstile check a native form can't show.
final class SignInViewController: UIViewController, ASWebAuthenticationPresentationContextProviding,
    ASAuthorizationControllerDelegate, ASAuthorizationControllerPresentationContextProviding {
    private unowned let flow: AppFlow
    private var busy = false { didSet { updateEnabled() } }
    /// The browser sign-in in flight, kept so it isn't released while its sheet shows.
    private var browserSession: ASWebAuthenticationSession?

    private let titleLabel = Controls.title(String(localized: "Sign in to HoldMyTrack"))
    /// Android's hint: smaller, the ink at 65%.
    private let intro = Controls.label(String(localized: "Sign in to see your tracks and fog of war on the map. The demo needs no signup: a shared, ready-made account you can look around but not change."),
                                       font: Typeface.sans(DesignTokens.Text.md, relativeTo: .subheadline), color: UIColor(resource: .ink).withAlphaComponent(0.65))
    private let email = Controls.field(String(localized: "Email"), id: "email")
    private let password = Controls.field(String(localized: "Password"), id: "password")
    private let errorLabel = Controls.error(id: "signInError")
    private let primary = Controls.primaryButton(String(localized: "Sign in"), id: "primary")
    private let forgot = Controls.textButton(String(localized: "Forgot password?"), id: "forgot")
    private let signUp = Controls.textButton(String(localized: "Don't have an account? Create one"), id: "signUp")
    /// "or" between the providers and the email form, shown with a provider.
    private let or = SignInViewController.orDivider(id: "providersOr")
    /// Holds Apple's button, which is remade when the theme changes: its style is fixed when made.
    private let apple = UIView()
    private let google = Controls.secondaryButton(String(localized: "Continue with Google"), id: "google")
    private let facebook = Controls.secondaryButton(String(localized: "Continue with Facebook"), id: "facebook")
    private let demo = Controls.secondaryButton(String(localized: "Try the demo"), id: "demo")

    /// Said over the form once, such as "Your account was deleted…" after Delete account.
    private let notice: String?

    init(flow: AppFlow, notice: String? = nil) {
        self.flow = flow
        self.notice = notice
        super.init(nibName: nil, bundle: nil)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("init(coder:) is not used") }

    /// The notice read out once the screen is up, after VoiceOver's own move to it.
    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        if let notice { UIAccessibility.post(notification: .announcement, argument: notice) }
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = UIColor(resource: .bg)

        email.keyboardType = .emailAddress
        email.textContentType = .username
        email.returnKeyType = .next
        password.isSecureTextEntry = true
        password.textContentType = .password
        password.returnKeyType = .go
        email.addAction(UIAction { [weak self] _ in self?.password.becomeFirstResponder() }, for: .editingDidEndOnExit)
        password.addAction(UIAction { [weak self] _ in self?.submit() }, for: .editingDidEndOnExit)

        primary.addAction(UIAction { [weak self] _ in self?.submit() }, for: .primaryActionTriggered)
        signUp.addAction(UIAction { [weak self] _ in self?.browserRoundTrip(.signup) }, for: .primaryActionTriggered)
        forgot.addAction(UIAction { [weak self] _ in self?.openForgot() }, for: .primaryActionTriggered)
        demo.addAction(UIAction { [weak self] _ in self?.startDemo() }, for: .primaryActionTriggered)
        google.addAction(UIAction { [weak self] _ in self?.browserRoundTrip(.provider(.google)) }, for: .primaryActionTriggered)
        facebook.addAction(UIAction { [weak self] _ in self?.browserRoundTrip(.provider(.facebook)) }, for: .primaryActionTriggered)
        for provider in [or, apple, google, facebook] { provider.isHidden = true }
        makeAppleButton()
        registerForTraitChanges([UITraitUserInterfaceStyle.self]) { (self: Self, _) in self.makeAppleButton() }

        // Android's order in one card: the providers, "or", the email form with Forgot under the
        // password, Sign in, Create one, "or", the demo.
        password.rightView = passwordToggle()
        password.rightViewMode = .always
        // Forgot under the password's right edge and Create one centred, by alignment alone.
        let forgotRow = UIStackView(arrangedSubviews: [forgot])
        forgotRow.axis = .vertical
        forgotRow.alignment = .trailing
        let signUpRow = UIStackView(arrangedSubviews: [signUp])
        signUpRow.axis = .vertical
        signUpRow.alignment = .center
        var top: [UIView] = [titleLabel]
        if let notice {
            let label = Controls.body(notice, color: UIColor(resource: .ink))
            label.accessibilityIdentifier = "signInNotice"
            let box = UIStackView(arrangedSubviews: [label])
            box.isLayoutMarginsRelativeArrangement = true
            box.directionalLayoutMargins = NSDirectionalEdgeInsets(top: 10, leading: 12, bottom: 10, trailing: 12)
            box.backgroundColor = Controls.noticeFill
            box.layer.cornerRadius = DesignTokens.Radius.sm
            top.append(box)
        }
        let card = Controls.column(top + [intro, apple, google, facebook, or, email, password, forgotRow, errorLabel, primary, signUpRow,
                                          Self.orDivider(id: "demoOr"), demo])
        card.setCustomSpacing(DesignTokens.Space.s24, after: intro)
        card.setCustomSpacing(DesignTokens.Space.s4, after: password)
        card.isLayoutMarginsRelativeArrangement = true
        card.directionalLayoutMargins = NSDirectionalEdgeInsets(top: 20, leading: 16, bottom: 20, trailing: 16)
        card.backgroundColor = UIColor(resource: .surface)
        card.layer.cornerRadius = DesignTokens.Radius.lg
        card.layer.borderWidth = 1
        card.layer.borderColor = UIColor(resource: .border).resolvedColor(with: traitCollection).cgColor
        registerForTraitChanges([UITraitUserInterfaceStyle.self]) { (self: Self, _) in
            card.layer.borderColor = UIColor(resource: .border).resolvedColor(with: self.traitCollection).cgColor
        }
        Controls.host(Controls.column([card]), in: self)
        updateEnabled()
        loadProviders()
    }

    /// "or" with a rule either side, as the web's and Android's dividers.
    private static func orDivider(id: String) -> UIView {
        func rule() -> UIView {
            let line = UIView()
            line.backgroundColor = UIColor(resource: .border)
            line.heightAnchor.constraint(equalToConstant: 1).isActive = true
            return line
        }
        let label = Controls.label(String(localized: "or"), font: Typeface.sans(DesignTokens.Text.sm, relativeTo: .footnote), color: UIColor(resource: .inkSecondary))
        label.setContentHuggingPriority(.required, for: .horizontal)
        label.accessibilityIdentifier = id
        let left = rule(), right = rule()
        let row = UIStackView(arrangedSubviews: [left, label, right])
        row.alignment = .center
        row.spacing = DesignTokens.Space.s12
        left.widthAnchor.constraint(equalTo: right.widthAnchor).isActive = true
        return row
    }

    /// The password's show toggle, as Android's end icon. It holds nothing strongly: the field
    /// holds it.
    private func passwordToggle() -> UIButton {
        // The padding lives in the configuration, so it counts whether the field sizes its right
        // view by the frame or by the button's own size.
        var config = UIButton.Configuration.plain()
        config.baseForegroundColor = UIColor(resource: .inkSecondary)
        config.contentInsets = NSDirectionalEdgeInsets(top: 0, leading: 19, bottom: 0, trailing: 19)
        let toggle = UIButton(configuration: config)
        toggle.accessibilityIdentifier = "showPassword"
        Self.renderToggle(toggle, shown: false)
        toggle.addAction(UIAction { [weak self, weak toggle] _ in
            guard let self, let toggle else { return }
            Self.flipSecure(self.password)
            Self.renderToggle(toggle, shown: !self.password.isSecureTextEntry)
        }, for: .primaryActionTriggered)
        toggle.frame = CGRect(x: 0, y: 0, width: 56, height: 44)
        return toggle
    }

    private static func renderToggle(_ toggle: UIButton, shown: Bool) {
        toggle.configuration?.image = Controls.icon(UIImage(resource: shown ? .eyeOff : .eye), size: 18)
        toggle.accessibilityLabel = shown ? String(localized: "signIn.hidePassword", defaultValue: "Hide password", comment: "Sign in: hide the password typed.")
            : String(localized: "signIn.showPassword", defaultValue: "Show password", comment: "Sign in: show the password typed.")
    }

    /// Shows or hides what's typed, keeping it: a field secured again would otherwise clear
    /// itself on the next keystroke. The cursor stays at the end.
    private static func flipSecure(_ field: UITextField) {
        let typed = field.text ?? ""
        field.isSecureTextEntry.toggle()
        if field.isSecureTextEntry {
            field.text = nil
            field.insertText(typed)
        }
        field.selectedTextRange = field.textRange(from: field.endOfDocument, to: field.endOfDocument)
    }

    func presentationAnchor(for session: ASWebAuthenticationSession) -> ASPresentationAnchor {
        view.window ?? ASPresentationAnchor()
    }

    func presentationAnchor(for controller: ASAuthorizationController) -> ASPresentationAnchor {
        view.window ?? ASPresentationAnchor()
    }

    // MARK: State

    private func updateEnabled() {
        for button in [primary, demo, google, facebook, signUp, forgot] { button.isEnabled = !busy }
        apple.isUserInteractionEnabled = !busy
        apple.alpha = busy ? 0.5 : 1
    }

    private func showError(_ message: String?) {
        errorLabel.text = message
        errorLabel.isHidden = message == nil
        if let message { UIAccessibility.post(notification: .announcement, argument: message) }
    }

    // MARK: Ways in

    private func loadProviders() {
        Task {
            // A failed request shows neither provider (apps/docs/SPEC.md FR-1.1).
            let providers = (try? await flow.api.providers()) ?? .none
            apple.isHidden = !providers.apple
            google.isHidden = !providers.google
            facebook.isHidden = !providers.facebook
            or.isHidden = !(providers.apple || providers.google || providers.facebook)
        }
    }

    private func submit() {
        guard !busy else { return }
        switch SignInFields.of(email: email.text ?? "", password: password.text ?? "") {
        case .missing:
            showError(String(localized: "signIn.missing", defaultValue: "Enter an email and a password.", comment: "Sign in: tapped with the email or the password empty."))
        case .submit(let address, let secret):
            run { try await $0.login(email: address, password: secret) }
        }
    }

    private func startDemo() {
        run { try await $0.demo() }
    }

    /// Runs a sign-in, showing the server's message when it refuses.
    private func run(_ signIn: @escaping @MainActor (APIClient) async throws -> SessionGrant) {
        busy = true
        showError(nil)
        Task {
            defer { busy = false }
            do {
                flow.signedIn(try await signIn(flow.api))
            } catch let error as APIError {
                if error != .outdated {
                    showError(error.serverMessage ?? String(localized: "Could not sign in."))
                }
            } catch {
                showError(String(localized: "Could not sign in."))
            }
        }
    }

    /// The server's own Google or Facebook flow, or its sign-up page, in the system's browser
    /// sheet, started with the challenge of a verifier only this screen holds; the code it ends
    /// with is redeemed with that verifier (root docs/IMPLEMENTATION.md §4.9).
    private func browserRoundTrip(_ browserFlow: BrowserFlow) {
        let verifier = OAuth.newVerifier()
        let challenge = OAuth.challenge(for: verifier)
        let base = flow.api.app.apiBaseURL
        let start = switch browserFlow {
        case .provider(let provider): OAuth.startURL(provider, base: base, timezone: TimeZone.current.identifier, challenge: challenge)
        case .signup: OAuth.signupURL(base: base, challenge: challenge)
        }
        let done: ASWebAuthenticationSession.CompletionHandler = { [weak self] url, error in
            Task { @MainActor in self?.finishBrowserRoundTrip(browserFlow, verifier: verifier, url: url, error: error) }
        }
        let session = if #available(iOS 17.4, *) {
            ASWebAuthenticationSession(url: start, callback: .customScheme(OAuth.callbackScheme), completionHandler: done)
        } else {
            ASWebAuthenticationSession(url: start, callbackURLScheme: OAuth.callbackScheme, completionHandler: done)
        }
        session.presentationContextProvider = self
        browserSession = session
        busy = true
        showError(nil)
        if !session.start() {
            busy = false
            showError(Self.message(OAuthFailure.of(nil, flow: browserFlow)))
        }
    }

    private func finishBrowserRoundTrip(_ browserFlow: BrowserFlow, verifier: String, url: URL?, error: Error?) {
        browserSession = nil
        if let error = error as? ASWebAuthenticationSessionError, error.code == .canceledLogin {
            busy = false
            return
        }
        switch url.map({ OAuthRedirect.of($0, hasVerifier: true) }) ?? .showError(nil) {
        case .exchange(let code):
            busy = false
            run { try await $0.handoff(code: code, verifier: verifier) }
        case .showError(let code):
            busy = false
            showError(Self.message(OAuthFailure.of(code, flow: browserFlow)))
        case .ignore:
            busy = false
        }
    }

    private static func message(_ failure: OAuthFailure) -> String {
        switch failure {
        case .noEmail:
            String(localized: "Your Facebook account didn't share an email address, and HoldMyTrack needs one. Try again and allow access to your email, or sign up with email and password.")
        case .emailInUse:
            String(localized: "An account with this email already exists. Sign in the way you usually do, or use “Forgot password?” to set a password.")
        case .failed(.google):
            String(localized: "Couldn't sign in with Google. Please try again.")
        case .failed(.facebook):
            String(localized: "Couldn't sign in with Facebook. Please try again.")
        case .signupFailed:
            String(localized: "Couldn't create your account. Please try again.")
        }
    }

    // MARK: Sign in with Apple

    /// Apple's own button, black on a light screen and white on a dark one, as Apple asks.
    private func makeAppleButton() {
        apple.subviews.forEach { $0.removeFromSuperview() }
        let style: ASAuthorizationAppleIDButton.Style = traitCollection.userInterfaceStyle == .dark ? .white : .black
        let button = ASAuthorizationAppleIDButton(authorizationButtonType: .continue, authorizationButtonStyle: style)
        button.cornerRadius = DesignTokens.Radius.md
        button.accessibilityIdentifier = "apple"
        // A UIControl, not a UIButton: it sends touchUpInside, never primaryActionTriggered.
        button.addAction(UIAction { [weak self] _ in self?.appleSignIn() }, for: .touchUpInside)
        button.translatesAutoresizingMaskIntoConstraints = false
        apple.addSubview(button)
        NSLayoutConstraint.activate([
            button.topAnchor.constraint(equalTo: apple.topAnchor),
            button.bottomAnchor.constraint(equalTo: apple.bottomAnchor),
            button.leadingAnchor.constraint(equalTo: apple.leadingAnchor),
            button.trailingAnchor.constraint(equalTo: apple.trailingAnchor),
            button.heightAnchor.constraint(equalToConstant: 48),
        ])
    }

    private func appleSignIn() {
        let request = ASAuthorizationAppleIDProvider().createRequest()
        request.requestedScopes = [.fullName, .email]
        let controller = ASAuthorizationController(authorizationRequests: [request])
        controller.delegate = self
        controller.presentationContextProvider = self
        busy = true
        showError(nil)
        controller.performRequests()
    }

    func authorizationController(controller: ASAuthorizationController, didCompleteWithAuthorization authorization: ASAuthorization) {
        guard let credential = authorization.credential as? ASAuthorizationAppleIDCredential,
              let codeData = credential.authorizationCode, let code = String(data: codeData, encoding: .utf8)
        else {
            busy = false
            showError(String(localized: "Couldn't sign in with Apple. Please try again."))
            return
        }
        let name = AppleSignIn.name(credential.fullName)
        busy = false
        run { try await $0.apple(code: code, name: name, timezone: TimeZone.current.identifier) }
    }

    func authorizationController(controller: ASAuthorizationController, didCompleteWithError error: Error) {
        busy = false
        // Closing Apple's sheet is no failure.
        if (error as? ASAuthorizationError)?.code == .canceled { return }
        showError(String(localized: "Couldn't sign in with Apple. Please try again."))
    }

    private func openForgot() {
        present(SFSafariViewController(url: flow.api.app.apiBaseURL.appending(path: "forgot")), animated: true)
    }
}
