package com.theblastbeast.controller;

import com.theblastbeast.api.AuthApiDelegate;
import com.theblastbeast.domain.vo.AuthResponse;
import com.theblastbeast.domain.vo.AuthUser;
import com.theblastbeast.domain.vo.ChangePasswordRequest;
import com.theblastbeast.domain.vo.InvitationAcceptRequest;
import com.theblastbeast.domain.vo.InvitationInfo;
import com.theblastbeast.domain.vo.LoginRequest;
import com.theblastbeast.domain.vo.LoginResponse;
import com.theblastbeast.domain.vo.TwoFactorCodeRequest;
import com.theblastbeast.domain.vo.TwoFactorConfirmRequest;
import com.theblastbeast.domain.vo.TwoFactorLoginRequest;
import com.theblastbeast.domain.vo.TwoFactorRecoveryCodesResponse;
import com.theblastbeast.domain.vo.TwoFactorSetupRequest;
import com.theblastbeast.domain.vo.TwoFactorSetupResponse;
import com.theblastbeast.domain.vo.TwoFactorStatus;
import com.theblastbeast.exception.BusinessException;
import com.theblastbeast.exception.ErrorCode;
import com.theblastbeast.security.AuthCookieService;
import com.theblastbeast.security.JwtService;
import com.theblastbeast.security.LoginRateLimiter;
import com.theblastbeast.security.UserPrincipal;
import com.theblastbeast.service.AuthenticationService;
import com.theblastbeast.service.AuthenticationService.AuthSession;
import com.theblastbeast.service.AuthenticationService.LoginResult;
import com.theblastbeast.service.InvitationService;
import com.theblastbeast.service.TwoFactorService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

@Slf4j
@Component
@RequiredArgsConstructor
public class AuthController implements AuthApiDelegate {

    private final AuthenticationService authenticationService;
    private final InvitationService invitationService;
    private final TwoFactorService twoFactorService;
    private final AuthCookieService authCookieService;
    private final LoginRateLimiter loginRateLimiter;

    @Override
    public ResponseEntity<LoginResponse> login(LoginRequest loginRequest) {
        String clientIp = clientIp();
        loginRateLimiter.check(clientIp, loginRequest.getEmail());
        log.debug("INIT - AuthController -> login() - email={}", loginRequest.getEmail());
        try {
            LoginResult result = authenticationService.login(
                    loginRequest.getEmail(), loginRequest.getPassword());
            // El paso 1 correcto limpia los fallos de contraseña, pero no el
            // bucket de 2FA: ese solo se limpia al completar el segundo paso.
            loginRateLimiter.reset(clientIp, loginRequest.getEmail());
            if (result.isTwoFactorRequired()) {
                LoginResponse response = new LoginResponse();
                response.setTwoFactorRequired(true);
                response.setChallengeToken(result.challengeToken());
                response.setChallengeExpiresIn((int) result.challengeExpiresIn());
                log.debug("END - AuthController -> login() - 2FA requerido");
                return ResponseEntity.ok(response);
            }
            AuthSession session = result.session();
            authCookieService.writeRefreshToken(session.refreshToken());
            log.debug("END - AuthController -> login() - user={}", session.user().getId());
            return ResponseEntity.ok(toLoginResponse(session));
        } catch (BusinessException exception) {
            if (exception.getErrorCode() == ErrorCode.INVALID_CREDENTIALS
                    || exception.getErrorCode() == ErrorCode.USER_DISABLED) {
                loginRateLimiter.recordFailure(clientIp, loginRequest.getEmail());
            }
            throw exception;
        }
    }

    @Override
    public ResponseEntity<AuthResponse> loginTwoFactor(TwoFactorLoginRequest twoFactorLoginRequest) {
        String clientIp = clientIp();
        JwtService.TwoFactorChallenge challenge = authenticationService
                .parseTwoFactorChallenge(twoFactorLoginRequest.getChallengeToken());
        loginRateLimiter.checkTwoFactor(challenge.email());
        log.debug("INIT - AuthController -> loginTwoFactor() - user={}", challenge.userId());
        try {
            AuthSession session = authenticationService.loginTwoFactor(
                    twoFactorLoginRequest.getChallengeToken(), twoFactorLoginRequest.getCode());
            loginRateLimiter.resetTwoFactor(challenge.email());
            loginRateLimiter.reset(clientIp, challenge.email());
            authCookieService.writeRefreshToken(session.refreshToken());
            log.debug("END - AuthController -> loginTwoFactor() - user={}", session.user().getId());
            return ResponseEntity.ok(toResponse(session));
        } catch (BusinessException exception) {
            if (exception.getErrorCode() == ErrorCode.TWO_FACTOR_CODE_INVALID) {
                loginRateLimiter.recordTwoFactorFailure(challenge.email());
            }
            throw exception;
        }
    }

    @Override
    public ResponseEntity<AuthResponse> refreshToken() {
        log.debug("INIT - AuthController -> refreshToken()");
        String rawToken = authCookieService.readRefreshToken()
                .orElseThrow(() -> new BusinessException(ErrorCode.REFRESH_TOKEN_INVALID));
        AuthSession session = authenticationService.refresh(rawToken);
        authCookieService.writeRefreshToken(session.refreshToken());
        log.debug("END - AuthController -> refreshToken() - user={}", session.user().getId());
        return ResponseEntity.ok(toResponse(session));
    }

    @Override
    public ResponseEntity<Void> logout() {
        log.debug("INIT - AuthController -> logout()");
        authCookieService.readRefreshToken().ifPresent(authenticationService::logout);
        authCookieService.clearRefreshToken();
        log.debug("END - AuthController -> logout()");
        return ResponseEntity.noContent().build();
    }

    @Override
    public ResponseEntity<AuthUser> getCurrentUser() {
        log.debug("INIT - AuthController -> getCurrentUser()");
        UserPrincipal principal = currentPrincipal();
        ResponseEntity<AuthUser> response =
                ResponseEntity.ok(authenticationService.currentUser(principal));
        log.debug("END - AuthController -> getCurrentUser() - user={}", principal.id());
        return response;
    }

    @Override
    public ResponseEntity<InvitationInfo> getInvitationInfo(String token) {
        log.debug("INIT - AuthController -> getInvitationInfo()");
        return ResponseEntity.ok(invitationService.info(token));
    }

    @Override
    public ResponseEntity<AuthResponse> acceptInvitation(InvitationAcceptRequest invitationAcceptRequest) {
        log.debug("INIT - AuthController -> acceptInvitation()");
        AuthSession session = invitationService.accept(invitationAcceptRequest);
        authCookieService.writeRefreshToken(session.refreshToken());
        log.debug("END - AuthController -> acceptInvitation() - user={}", session.user().getId());
        return ResponseEntity.ok(toResponse(session));
    }

    @Override
    public ResponseEntity<Void> changePassword(ChangePasswordRequest changePasswordRequest) {
        log.debug("INIT - AuthController -> changePassword()");
        UserPrincipal principal = currentPrincipal();
        authenticationService.changePassword(principal,
                changePasswordRequest.getCurrentPassword(), changePasswordRequest.getNewPassword());
        // Al cambiar la contraseña se revocan los refrescos y se borra la cookie:
        // el usuario vuelve a iniciar sesión con la contraseña nueva.
        authCookieService.clearRefreshToken();
        log.debug("END - AuthController -> changePassword() - user={}", principal.id());
        return ResponseEntity.noContent().build();
    }

    @Override
    public ResponseEntity<TwoFactorStatus> getTwoFactorStatus() {
        return ResponseEntity.ok(twoFactorService.status(currentPrincipal()));
    }

    @Override
    public ResponseEntity<TwoFactorSetupResponse> setupTwoFactor(TwoFactorSetupRequest twoFactorSetupRequest) {
        log.debug("INIT - AuthController -> setupTwoFactor()");
        TwoFactorSetupResponse response = twoFactorService.setup(
                currentPrincipal(), twoFactorSetupRequest.getPassword());
        log.debug("END - AuthController -> setupTwoFactor()");
        return ResponseEntity.ok(response);
    }

    @Override
    public ResponseEntity<TwoFactorRecoveryCodesResponse> enableTwoFactor(
            TwoFactorCodeRequest twoFactorCodeRequest) {
        log.debug("INIT - AuthController -> enableTwoFactor()");
        TwoFactorRecoveryCodesResponse response = twoFactorService.enable(
                currentPrincipal(), twoFactorCodeRequest.getCode());
        log.debug("END - AuthController -> enableTwoFactor()");
        return ResponseEntity.ok(response);
    }

    @Override
    public ResponseEntity<Void> disableTwoFactor(TwoFactorConfirmRequest twoFactorConfirmRequest) {
        log.debug("INIT - AuthController -> disableTwoFactor()");
        twoFactorService.disable(currentPrincipal(),
                twoFactorConfirmRequest.getPassword(), twoFactorConfirmRequest.getCode());
        log.debug("END - AuthController -> disableTwoFactor()");
        return ResponseEntity.noContent().build();
    }

    @Override
    public ResponseEntity<TwoFactorRecoveryCodesResponse> regenerateTwoFactorRecoveryCodes(
            TwoFactorConfirmRequest twoFactorConfirmRequest) {
        log.debug("INIT - AuthController -> regenerateTwoFactorRecoveryCodes()");
        TwoFactorRecoveryCodesResponse response = twoFactorService.regenerateRecoveryCodes(
                currentPrincipal(),
                twoFactorConfirmRequest.getPassword(), twoFactorConfirmRequest.getCode());
        log.debug("END - AuthController -> regenerateTwoFactorRecoveryCodes()");
        return ResponseEntity.ok(response);
    }

    private UserPrincipal currentPrincipal() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof UserPrincipal principal)) {
            throw new BusinessException(ErrorCode.AUTH_REQUIRED);
        }
        return principal;
    }

    /**
     * IP del cliente tal y como la ve el contenedor. Caddy sobrescribe
     * {@code X-Forwarded-For} con la IP real y Spring la aplica a
     * {@code getRemoteAddr()} mediante {@code forward-headers-strategy: framework}.
     *
     * <p>No se inyecta {@code HttpServletRequest} en el constructor para que el
     * perfil {@code reset-password}, que no levanta un contexto web, pueda
     * cargar este bean.
     */
    private String clientIp() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes instanceof ServletRequestAttributes servletAttributes) {
            String remoteAddr = servletAttributes.getRequest().getRemoteAddr();
            if (remoteAddr != null && !remoteAddr.isBlank()) {
                return remoteAddr;
            }
        }
        return "unknown";
    }

    private AuthResponse toResponse(AuthSession session) {
        AuthResponse response = new AuthResponse();
        response.setAccessToken(session.accessToken());
        response.setTokenType("Bearer");
        response.setExpiresIn((int) session.expiresIn());
        response.setUser(authenticationService.currentUser(
                new UserPrincipal(session.user().getId(), session.user().getEmail(),
                        session.user().getDisplayName(), session.user().getRole())));
        return response;
    }

    private LoginResponse toLoginResponse(AuthSession session) {
        AuthResponse auth = toResponse(session);
        LoginResponse response = new LoginResponse();
        response.setTwoFactorRequired(false);
        response.setAccessToken(auth.getAccessToken());
        response.setTokenType(auth.getTokenType());
        response.setExpiresIn(auth.getExpiresIn());
        response.setUser(auth.getUser());
        return response;
    }
}
