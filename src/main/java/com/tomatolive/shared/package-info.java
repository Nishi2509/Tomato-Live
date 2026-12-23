/**
 * Cross-cutting code (security, errors, docs, config). An OPEN module (ADR-0006): other modules
 * may use any of its types, including the sub-packages.
 */
@ApplicationModule(type = ApplicationModule.Type.OPEN)
package com.tomatolive.shared;

import org.springframework.modulith.ApplicationModule;
