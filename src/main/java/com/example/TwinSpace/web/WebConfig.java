package com.example.TwinSpace.web;

import com.example.TwinSpace.sim.TwinEngine;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final TwinEngine engine;

    public WebConfig(TwinEngine engine) {
        this.engine = engine;
    }

    /** The web server accepts requests before the twin has loaded; hold API calls until it is ready. */
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) {
                engine.awaitReady();
                return true;
            }
        }).addPathPatterns("/api/**");
    }
}
