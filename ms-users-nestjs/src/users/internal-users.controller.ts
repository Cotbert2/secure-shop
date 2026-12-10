import { Controller, Get, Param, ParseUUIDPipe, UseGuards, VERSION_NEUTRAL } from '@nestjs/common';
import { SkipThrottle } from '@nestjs/throttler';
import { Public } from '../auth/decorators/public/public.decorator.js';
import { ServiceTokenGuard } from '../auth/guards/service-token/service-token.guard.js';
import { UsersService } from './users.service.js';

/**
 * Service-to-service API. It lives outside the /api prefix and is not
 * reachable through the gateway. Marked public only to skip the JWT guard;
 * ServiceTokenGuard authenticates the caller instead.
 */
@Public()
@SkipThrottle()
@UseGuards(ServiceTokenGuard)
@Controller({ path: 'internal/v1/users', version: VERSION_NEUTRAL })
export class InternalUsersController {
  constructor(private readonly usersService: UsersService) {}

  @Get(':userId')
  lookup(@Param('userId', new ParseUUIDPipe({ version: '4' })) userId: string) {
    return this.usersService.lookupForService(userId);
  }
}
