package vn.anpay.backend.common.security;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import vn.anpay.backend.common.api.RequestLoggingFilter;
import vn.anpay.backend.user.repository.UserRepository;
import java.io.IOException;
import java.util.*;

@Component
public class AuthenticationFilter extends OncePerRequestFilter {
    private static final Logger log = LoggerFactory.getLogger(AuthenticationFilter.class);
    private final JwtService jwt;
    private final UserRepository users;
    public AuthenticationFilter(JwtService jwt, UserRepository users) {
        this.jwt=jwt;
        this.users=users;

    }
    protected void doFilterInternal(HttpServletRequest req,HttpServletResponse res,FilterChain chain)throws ServletException,IOException {
        String h=req.getHeader("Authorization");
        if(h!=null&&h.startsWith("Bearer ")) try {
            var c=jwt.verify(h.substring(7));
            String sid = c.getStringClaim("sid");
            if ("access".equals(c.getStringClaim("token_type")) && sid != null) {
                UUID userId = UUID.fromString(c.getSubject());
                UUID sessionId = UUID.fromString(sid);
                boolean active = extendsSession(req)
                        ? users.extendSessionDeadline(userId, sessionId, UserRepository.SESSION_IDLE_MINUTES) == 1
                        : users.isSessionActive(userId, sessionId);
                if (active) {
                    var principal = new CurrentUser(userId, sessionId);
                    var authentication = new UsernamePasswordAuthenticationToken(
                            principal, null, List.of(new SimpleGrantedAuthority("ROLE_USER")));
                    SecurityContextHolder.getContext().setAuthentication(authentication);
                    req.setAttribute(RequestLoggingFilter.AUTHENTICATED_USER_ATTRIBUTE, c.getSubject());
                }
            }

        } catch(Exception exception) {
            log.debug("JWT authentication rejected for {} {} reason={}",
                    req.getMethod(), req.getRequestURI(), exception.getClass().getSimpleName());

        }
        chain.doFilter(req,res);

    }

    private static boolean extendsSession(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        // Flutter polls GET /me while the app is open. Push registration also runs automatically.
        boolean sessionCheck = "GET".equals(request.getMethod()) && "/api/v1/me".equals(path);
        return path.startsWith("/api/v1/")
                && !sessionCheck
                && !path.startsWith("/api/v1/auth/")
                && !path.startsWith("/api/v1/push/");
    }

}
