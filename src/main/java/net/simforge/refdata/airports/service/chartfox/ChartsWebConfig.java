package net.simforge.refdata.airports.service.chartfox;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;

/**
 * The rate limit of everything under /chartfox/v1/. An interceptor: it runs after the CORS headers are set,
 * so the panel can read the answer 429.
 */
@Configuration
public class ChartsWebConfig implements WebMvcConfigurer {
    private static final Logger logger = LoggerFactory.getLogger(ChartsWebConfig.class);
    private final RateLimiter rateLimiter;

    @Autowired
    public ChartsWebConfig(final RateLimiter rateLimiter) {
        this.rateLimiter = rateLimiter;
    }

    @Override
    public void addInterceptors(final InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(final HttpServletRequest request, final HttpServletResponse response, final Object handler) throws IOException {
                if ("OPTIONS".equals(request.getMethod())) {
                    return true; // the preflight of the browser
                }
                final int wait = rateLimiter.acquire(request.getRemoteAddr());
                if (wait == 0) {
                    return true;
                }
                logger.info("Answer: 429 to {}, the limit of the address is reached", request.getRequestURI());
                response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
                response.setHeader("Retry-After", String.valueOf(wait));
                response.setContentType("application/json");
                response.getWriter().write("{\"error\":\"too_many_requests\",\"message\":\"Too many requests\"}");
                return false;
            }
        }).addPathPatterns("/chartfox/v1/**");
    }
}
