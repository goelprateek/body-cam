import { Injectable, signal, inject } from '@angular/core';
import { BreakpointObserver } from '@angular/cdk/layout';

@Injectable({
  providedIn: 'root'
})
export class LayoutService {
  private readonly breakpointObserver = inject(BreakpointObserver);

  readonly sidebarExpanded = signal(false);
  readonly isMobile = signal(false);

  constructor() {
    this.breakpointObserver.observe(['(max-width: 768px)']).subscribe((result) => {
      this.isMobile.set(result.matches);
      // Auto-collapse sidebar on transition to mobile
      if (result.matches) {
        this.sidebarExpanded.set(false);
      }
    });
  }

  toggleSidebar(): void {
    this.sidebarExpanded.update((v) => !v);
  }
}

