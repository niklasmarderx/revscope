import { ApplicationConfig } from '@angular/core';
import { provideHttpClient } from '@angular/common/http';
import { provideRouter } from '@angular/router';
import { provideMcpClient } from '@niklascoding/ngx-mcp';
import { routes } from './app.routes';

export const appConfig: ApplicationConfig = {
  providers: [
    provideRouter(routes),
    provideHttpClient(),
    provideMcpClient({
      serverUrl: 'http://localhost:8080/mcp',
      transport: 'streamable-http',
      autoConnect: false,
    }),
  ],
};
