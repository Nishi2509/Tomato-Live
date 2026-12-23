package com.tomatolive.identity.internal;

import com.tomatolive.identity.MenuItemInfo;
import java.util.List;

record MenuResponse(List<MenuItemInfo> items) {}
