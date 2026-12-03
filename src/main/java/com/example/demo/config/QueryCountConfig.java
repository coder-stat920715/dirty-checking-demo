package com.example.demo.config;

import javax.sql.DataSource;

import net.ttddyy.dsproxy.support.ProxyDataSource;
import net.ttddyy.dsproxy.support.ProxyDataSourceBuilder;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wraps the application DataSource in a datasource-proxy {@link ProxyDataSource}.
 * Every JDBC statement is classified (SELECT/INSERT/UPDATE/DELETE) and recorded in the
 * thread-local {@code net.ttddyy.dsproxy.QueryCountHolder}, which tests read and clear.
 *
 * Declared as a static BeanPostProcessor so the proxy is in place before Hibernate's
 * EntityManagerFactory obtains the DataSource.
 */
@Configuration(proxyBeanMethods = false)
public class QueryCountConfig {

    @Bean
    static BeanPostProcessor queryCountingDataSourcePostProcessor() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (bean instanceof DataSource ds && !(bean instanceof ProxyDataSource)) {
                    return ProxyDataSourceBuilder.create(ds)
                            .name("query-counter")
                            .countQuery()          // feeds QueryCountHolder (thread-local)
                            .build();
                }
                return bean;
            }
        };
    }
}
