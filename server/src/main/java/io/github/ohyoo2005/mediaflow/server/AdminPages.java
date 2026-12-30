package io.github.ohyoo2005.mediaflow.server;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
class AdminPages implements WebMvcConfigurer {

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        registry.addRedirectViewController("/admin", "/admin/index.html");
        registry.addRedirectViewController("/admin/", "/admin/index.html");
        // the query carries the playlist token, so it has to survive the redirect
        registry.addRedirectViewController("/player", "/player/index.html").setKeepQueryParams(true);
        registry.addRedirectViewController("/player/", "/player/index.html").setKeepQueryParams(true);
    }
}
