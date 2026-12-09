(function () {
  'use strict';
  var sections = Array.prototype.slice.call(document.querySelectorAll('main > .hero, main > .section'));
  if (sections.length < 2) {
    document.documentElement.classList.remove('snap-home');
    return;
  }
  var header = document.querySelector('.site-header');
  var footer = document.querySelector('.site-footer');
  var media = window.matchMedia('(min-width: 1024px)');
  var reduced = window.matchMedia('(prefers-reduced-motion: reduce)');
  var current = 0;
  var accumulated = 0;
  var gestureLocked = false;
  var gestureTimer = 0;
  var navigationTarget = -1;
  var navigationTimer = 0;
  var animationLockUntil = 0;
  var snapFreeTimer = 0;
  var fitFrame = 0;
  function headerHeight() { return header ? header.getBoundingClientRect().height : 0; }
  function enabled() { return media.matches; }
  function setSnap(on) {
    document.documentElement.classList.toggle('snap-home', on);
    if (!on) {
      navigationTarget = -1;
      window.clearTimeout(navigationTimer);
      window.clearTimeout(snapFreeTimer);
      document.documentElement.classList.remove('snap-free');
    }
  }
  // 程序化滚动期间先关掉原生 snap，滚动结束后再恢复；慢网下原生 snap
  // 会和 scrollTo 的平滑滚动互相抢位置，导致停在两节之间。
  function releaseSnap() {
    window.clearTimeout(snapFreeTimer);
    document.documentElement.classList.add('snap-free');
  }
  function restoreSnapSoon() {
    window.clearTimeout(snapFreeTimer);
    snapFreeTimer = window.setTimeout(function () {
      document.documentElement.classList.remove('snap-free');
    }, 120);
  }
  function scrollBehavior() {
    // 慢网/页面尚未加载完时用即时跳转，避免长任务把平滑动画拖到半截。
    return !reduced.matches && document.readyState === 'complete' ? 'smooth' : 'auto';
  }
  function sectionTop(index) { return Math.max(0, sections[index].offsetTop - headerHeight()); }
  function nearestSection() {
    var y = window.scrollY;
    var best = 0;
    var distance = Infinity;
    sections.forEach(function (section, index) {
      var d = Math.abs(y - sectionTop(index));
      if (d < distance) { distance = d; best = index; }
    });
    return best;
  }
  function finishNavigation() {
    restoreSnapSoon();
    if (navigationTarget < 0) return;
    var target = navigationTarget;
    navigationTarget = -1;
    window.clearTimeout(navigationTimer);
    current = nearestSection();
    // 慢网下滚动期间图片/字体可能改变节高，结束后按新偏移再贴一次目标节。
    if (current !== target) {
      goTo(target);
    } else {
      queueFit();
    }
  }
  function goTo(index) {
    var target = Math.max(0, Math.min(sections.length - 1, index));
    if (target === current && Math.abs(window.scrollY - sectionTop(target)) < 2) return;
    current = target;
    navigationTarget = target;
    animationLockUntil = performance.now() + 1200;
    releaseSnap();
    window.clearTimeout(navigationTimer);
    window.scrollTo({ top: sectionTop(target), behavior: scrollBehavior() });
    navigationTimer = window.setTimeout(finishNavigation, 1500);
  }
  function atFooter() {
    var max = document.documentElement.scrollHeight - window.innerHeight;
    return max > 0 && window.scrollY >= max - 2;
  }
  function footerVisible() {
    return !!footer && footer.getBoundingClientRect().top < window.innerHeight - 2;
  }

  function goFooter() {
    if (!footer) return;
    navigationTarget = sections.length - 1;
    animationLockUntil = performance.now() + 1200;
    releaseSnap();
    window.clearTimeout(navigationTimer);
    window.scrollTo({
      top: Math.max(0, document.documentElement.scrollHeight - window.innerHeight),
      behavior: scrollBehavior()
    });
    navigationTimer = window.setTimeout(finishNavigation, 1500);
  }
  function normalizeDelta(event) {
    if (event.deltaMode === 1) return event.deltaY * 16;
    if (event.deltaMode === 2) return event.deltaY * window.innerHeight;
    return event.deltaY;
  }
  function onWheel(event) {
    if (!enabled()) return;
    if (event.ctrlKey) return;
    if (Math.abs(event.deltaY) <= Math.abs(event.deltaX)) return;
    // 整页吸附优先：滚轮始终由脚本翻页，不交给原生滚动
    event.preventDefault();
    window.clearTimeout(gestureTimer);
    gestureTimer = window.setTimeout(function () {
      accumulated = 0;
      gestureLocked = false;
    }, 220);
    if (navigationTarget >= 0 || performance.now() < animationLockUntil) return;
    accumulated += normalizeDelta(event);
    // 触控板/高分辨率滚轮的单次 delta 很小，阈值降到 4，避免“前几下没反应”
    if (gestureLocked || Math.abs(accumulated) < 4) return;
    var direction = accumulated > 0 ? 1 : -1;
    accumulated = 0;
    gestureLocked = true;
    if (direction < 0 && atFooter()) { goTo(sections.length - 1); return; }
    if (direction < 0 && current === 0) return;
    if (direction > 0 && current === sections.length - 1) { goFooter(); return; }
    goTo(current + direction);
  }
  function onKeyDown(event) {
    if (!enabled()) return;
    if (event.altKey || event.ctrlKey || event.metaKey) return;
    if (event.target.closest('a,button,input,textarea,select,[contenteditable]')) return;
    if (['ArrowDown', 'PageDown', ' '].indexOf(event.key) >= 0) {
      event.preventDefault(); goTo(current + 1);
    } else if (['ArrowUp', 'PageUp'].indexOf(event.key) >= 0) {
      event.preventDefault(); goTo(current - 1);
    } else if (event.key === 'Home') {
      event.preventDefault(); goTo(0);
    } else if (event.key === 'End') {
      goFooter();
    }
  }
  function onScroll() {
    if (navigationTarget >= 0) return;
    current = nearestSection();
  }

  // 小屏：把每节内容按可用宽高等比缩小，保证整节完整可见（zoom 会参与布局）
  function fitSections() {
    var mobile = window.innerWidth < 1024;
    var availHeight = Math.max(240, window.innerHeight - headerHeight() - 8);
    var availWidth = Math.max(240, window.innerWidth - 16);
    sections.forEach(function (section) {
      var inner = section.querySelector('.home-hero-inner')
        || section.querySelector('.wrap')
        || section.firstElementChild
        || section;
      inner.style.zoom = '';
      if (!mobile) return;
      var naturalHeight = inner.offsetHeight || 1;
      var naturalWidth = inner.offsetWidth || 1;
      // 节自身还有上下 padding，缩放目标是「可用高度 - padding」
      var sectionStyle = window.getComputedStyle(section);
      var padding = (parseFloat(sectionStyle.paddingTop) || 0)
        + (parseFloat(sectionStyle.paddingBottom) || 0);
      var targetHeight = Math.max(160, availHeight - padding);
      var scale = Math.min(1, targetHeight / naturalHeight, availWidth / naturalWidth);
      if (scale < 0.999) inner.style.zoom = String(scale);
    });
  }

  function queueFit() {
    if (fitFrame) return;
    fitFrame = window.requestAnimationFrame(function () {
      fitFrame = 0;
      fitSections();
      if (navigationTarget >= 0) return;
      // 页脚（协议信息）不是 main 里的 section，不能让“贴回当前节”把它顶掉。
      if (footerVisible()) {
        current = sections.length - 1;
        if (atFooter()) {
          releaseSnap();
          window.scrollTo({
            top: Math.max(0, document.documentElement.scrollHeight - window.innerHeight),
            behavior: 'auto'
          });
          restoreSnapSoon();
        }
        return;
      }
      var index = nearestSection();
      current = index;
      var top = sectionTop(index);
      // 慢网图片/字体加载后节高会变，重新贴回当前节，避免停在半屏。
      if (Math.abs(window.scrollY - top) > 2) {
        releaseSnap();
        window.scrollTo({ top: top, behavior: 'auto' });
        restoreSnapSoon();
      }
    });
  }

  // 触屏：只做整页翻页，不允许节内自由滚动（与滚轮策略一致）
  var touchStartX = 0;
  var touchStartY = 0;
  var touchTracking = false;

  function onTouchStart(event) {
    if (event.touches.length !== 1) { touchTracking = false; return; }
    var target = event.target;
    if (target.closest && target.closest('a,button,input,textarea,select,[contenteditable]')) {
      touchTracking = false;
      return;
    }
    touchTracking = true;
    touchStartX = event.touches[0].clientX;
    touchStartY = event.touches[0].clientY;
  }

  function onTouchMove(event) {
    if (!touchTracking || event.touches.length !== 1) return;
    var dy = event.touches[0].clientY - touchStartY;
    var dx = event.touches[0].clientX - touchStartX;
    if (Math.abs(dy) > Math.abs(dx) && Math.abs(dy) > 6) event.preventDefault();
  }

  function onTouchEnd(event) {
    if (!touchTracking) return;
    touchTracking = false;
    var touch = event.changedTouches[0];
    var dy = touch.clientY - touchStartY;
    var dx = touch.clientX - touchStartX;
    if (Math.abs(dy) < 30 || Math.abs(dy) <= Math.abs(dx)) return;
    if (navigationTarget >= 0) return;
    var direction = dy < 0 ? 1 : -1;
    if (direction > 0 && current === sections.length - 1) { goFooter(); return; }
    if (direction < 0 && current === 0) return;
    goTo(current + direction);
  }

  window.addEventListener('touchstart', onTouchStart, { passive: true });
  window.addEventListener('touchmove', onTouchMove, { passive: false });
  window.addEventListener('touchend', onTouchEnd, { passive: true });
  window.addEventListener('wheel', onWheel, { passive: false });
  window.addEventListener('keydown', onKeyDown);
  window.addEventListener('scroll', onScroll, { passive: true });
  if ('onscrollend' in window) {
    window.addEventListener('scrollend', finishNavigation, { passive: true });
  }
  var signature = document.querySelector('.home-hero object');
  var signatureTimer = 0;
  var signatureReloads = 0;

  function replaySignature() {
    if (!signature || reduced.matches || document.hidden) return;
    var doc = signature.contentDocument;
    if (!doc) {
      if (signatureReloads >= 3) return;
      signatureReloads++;
      try {
        var url = new URL(signature.data, window.location.href);
        url.searchParams.set('replay', String(Date.now()));
        signature.data = url.href;
      } catch (e) {}
      return;
    }
    var paths = Array.prototype.slice.call(doc.querySelectorAll('path'));
    if (!paths.length) return;
    var saved = paths.map(function (path) { return path.style.animation; });
    paths.forEach(function (path) { path.style.animation = 'none'; });
    void signature.getBoundingClientRect();
    paths.forEach(function (path, index) { path.style.animation = saved[index]; });
  }

  function scheduleSignature() {
    window.clearInterval(signatureTimer);
    if (!signature || reduced.matches) return;
    signatureTimer = window.setInterval(replaySignature, 12000);
  }

  if (signature) {
    signature.addEventListener('load', function () {
      signatureReloads = 0;
      scheduleSignature();
    });
    scheduleSignature();
  }
  if (reduced.addEventListener) {
    reduced.addEventListener('change', scheduleSignature);
  } else if (reduced.addListener) {
    reduced.addListener(scheduleSignature);
  }
  document.addEventListener('visibilitychange', function () {
    if (document.hidden) {
      window.clearInterval(signatureTimer);
      signatureTimer = 0;
    } else {
      scheduleSignature();
    }
  });

  // 图片进入视口时轻微上浮 + 淡入；卡片堆叠时逐张滑入。
  var phoneFrames = Array.prototype.slice.call(document.querySelectorAll('.phone-frame'));
  var recordStacks = Array.prototype.slice.call(document.querySelectorAll('.record-stack'));
  if ((phoneFrames.length || recordStacks.length) && 'IntersectionObserver' in window) {
    var revealObserver = new IntersectionObserver(function (entries) {
      entries.forEach(function (entry) {
        if (!entry.isIntersecting) return;
        entry.target.classList.add('is-visible');
        revealObserver.unobserve(entry.target);
      });
    }, { threshold: 0.22 });
    phoneFrames.forEach(function (frame) {
      frame.classList.add('reveal-pending');
      revealObserver.observe(frame);
    });
    recordStacks.forEach(function (stack) {
      stack.classList.add('reveal-ready');
      revealObserver.observe(stack);
    });
    // 兜底：观察器不回调时，3 秒后也把内容显示出来
    window.setTimeout(function () {
      phoneFrames.forEach(function (frame) { frame.classList.add('is-visible'); });
    }, 3000);
  }

  // 子页面内容跟随滚动从上方落下，滚动位置决定进度，不做一次性播放。
  var motionSections = sections.filter(function (section) {
    return section.classList.contains('feature-page') || section.classList.contains('download-final');
  });
  var entranceFrame = 0;

  function updateEntrance() {
    entranceFrame = 0;
    var vh = window.innerHeight;
    var startShift = window.innerWidth <= 620 ? -38 : -72;
    motionSections.forEach(function (section) {
      var rect = section.getBoundingClientRect();
      var progress = (vh - rect.top) / (vh * 0.62);
      progress = Math.max(0, Math.min(1, progress));
      if (reduced.matches) progress = 1;
      section.style.setProperty('--enter-shift', ((1 - progress) * startShift).toFixed(1) + 'px');
      section.style.setProperty('--enter-opacity', progress.toFixed(3));
    });
  }

  function queueEntrance() {
    if (entranceFrame) return;
    entranceFrame = window.requestAnimationFrame(updateEntrance);
  }

  motionSections.forEach(function (section) {
    section.classList.add('scroll-ready');
  });
  window.addEventListener('scroll', queueEntrance, { passive: true });
  window.addEventListener('resize', queueEntrance);
  updateEntrance();

  queueFit();
  Array.prototype.forEach.call(document.querySelectorAll('main img, main object'), function (el) {
    // 慢网下图片是逐步解码的：每次加载完成都重新量一次节高并贴回当前节。
    el.addEventListener('load', queueFit, { passive: true });
    el.addEventListener('error', queueFit, { passive: true });
  });
  if (document.fonts && document.fonts.ready) {
    document.fonts.ready.then(queueFit).catch(function () {});
  }
  window.addEventListener('resize', queueFit);
  window.addEventListener('load', queueFit);

  setSnap(true);
  current = nearestSection();
})();
