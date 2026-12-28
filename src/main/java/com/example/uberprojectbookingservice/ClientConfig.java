package com.example.uberprojectbookingservice;

import com.example.contracts.ServiceNames;
import com.example.websupport.ServiceClients;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class ClientConfig {

    @Bean
    EntityClient entityClient(ServiceClients clients) {
        return clients.create(EntityClient.class, ServiceNames.ENTITY);
    }

    @Bean
    LocationClient locationClient(ServiceClients clients) {
        return clients.create(LocationClient.class, ServiceNames.LOCATION);
    }

    @Bean
    SocketClient socketClient(ServiceClients clients) {
        return clients.create(SocketClient.class, ServiceNames.SOCKET);
    }
}
