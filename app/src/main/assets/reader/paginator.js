var currentLogicalPage = 0;
var lastReadingAnchor = null;
var lastCleanMetrics = null;
var __nrConfig = window.__NR_CONFIG__ || { initialTargetOffset: 0, pageAnimation: 'slide' };
var awaitingTargetOffsetScroll = (__nrConfig.initialTargetOffset > 0);
var pendingStyleAnchor = null;
var styleReflowRaf1 = null;
var styleReflowRaf2 = null;
var animTimer = null;
var scrollAnimFrame = null;
var currentAnimationMode = __nrConfig.pageAnimation || 'slide';

function cancelPendingStyleReflow() {
    if (styleReflowRaf1 !== null) {
        cancelAnimationFrame(styleReflowRaf1);
        styleReflowRaf1 = null;
    }
    if (styleReflowRaf2 !== null) {
        cancelAnimationFrame(styleReflowRaf2);
        styleReflowRaf2 = null;
    }
}

window.setPageAnimation = function(mode) {
    if (mode) currentAnimationMode = String(mode).toLowerCase();
};

function getFxOverlay() {
    return document.getElementById('page-turn-fx');
}

function getViewport() {
    return document.getElementById('page-viewport');
}

function getContainer() {
    return document.getElementById('content-container') || document.body;
}

function syncViewportMetrics() {
    var vp = getViewport();
    var container = getContainer();
    if (!vp || !container) return;
    var vw = Math.floor(vp.clientWidth || window.innerWidth || document.documentElement.clientWidth || 360);
    var vh = Math.floor(vp.clientHeight || window.innerHeight || 600);
    if (vw > 0) {
        container.style.width = vw + 'px';
        container.style.columnWidth = vw + 'px';
        container.style.webkitColumnWidth = vw + 'px';
        container.style.columnGap = '0px';
        container.style.webkitColumnGap = '0px';
    }
    if (vh > 0) {
        container.style.height = vh + 'px';
    }
}

function getPageWidth() {
    var vp = getViewport();
    if (vp && vp.clientWidth > 0) return Math.floor(vp.clientWidth);
    if (window.innerWidth > 0) return Math.floor(window.innerWidth);
    return Math.floor(document.documentElement.clientWidth || 360);
}

function getTotalWidth() {
    var vw = getPageWidth();
    var vp = getViewport();
    var container = getContainer();
    var sw = Math.max(
        (vp && vp.scrollWidth) ? vp.scrollWidth : vw,
        (container && container.scrollWidth) ? container.scrollWidth : vw
    );
    try {
        var vpRect = vp ? vp.getBoundingClientRect() : { left: 0 };
        var scrollLeft = vp ? vp.scrollLeft : 0;
        var lastEl = container.lastElementChild;
        if (lastEl) {
            var lastRect = lastEl.getBoundingClientRect();
            var rightEdge = (lastRect.right - vpRect.left) + scrollLeft;
            if (rightEdge > sw) sw = rightEdge;
        }
    } catch (e) {}
    return Math.max(sw, vw);
}

function getTotalPages() {
    var vw = getPageWidth();
    var totalWidth = getTotalWidth();
    return Math.max(1, Math.ceil((totalWidth - 2) / vw));
}

function getElementAbsLeft(el) {
    var vp = getViewport();
    var vpRect = vp ? vp.getBoundingClientRect() : { left: 0 };
    var scrollLeft = vp ? vp.scrollLeft : 0;
    var eRect = el.getBoundingClientRect();
    return (eRect.left - vpRect.left) + scrollLeft;
}

function getFirstVisiblePositionOnPage(pageIndex) {
    var vw = getPageWidth();
    var vp = getViewport();
    var vpRect = vp ? vp.getBoundingClientRect() : { left: 0 };
    var scrollLeft = vp ? vp.scrollLeft : 0;
    var pageLeft = pageIndex * vw;
    var pageRight = (pageIndex + 1) * vw;

    var container = getContainer();
    var children = container ? container.children : null;
    if (!children || children.length === 0) {
        return { offset: 0, textAnchor: '', chapterId: null };
    }

    var lo = 0, hi = children.length - 1, idx = children.length;
    while (lo <= hi) {
        var mid = (lo + hi) >> 1;
        var mr = children[mid].getBoundingClientRect();
        var mAbsRight = (mr.right - vpRect.left) + scrollLeft;
        if (mAbsRight > pageLeft + 2) {
            idx = mid;
            hi = mid - 1;
        } else {
            lo = mid + 1;
        }
    }

    var startCheck = Math.max(0, idx - 2);
    var endCheck = Math.min(children.length - 1, idx + 5);
    var fallbackResult = null;
    var range = document.createRange();

    for (var i = startCheck; i <= endCheck; i++) {
        var el = children[i];
        var r = el.getBoundingClientRect();
        if (r.width <= 0 && r.height <= 0) continue;
        var elAbsLeft = (r.left - vpRect.left) + scrollLeft;
        var elAbsRight = (r.right - vpRect.left) + scrollLeft;
        if (elAbsRight <= pageLeft + 2) continue;
        if (elAbsLeft >= pageRight - 2) break;

        var baseAttr = el.getAttribute ? el.getAttribute('data-offset') : null;
        var baseOffset = baseAttr !== null ? (parseInt(baseAttr, 10) || 0) : 0;
        if (baseOffset <= 0 && el.querySelector) {
            var subOffEl = el.querySelector('[data-offset]');
            if (subOffEl) {
                baseOffset = parseInt(subOffEl.getAttribute('data-offset'), 10) || 0;
            }
        }
        var chapterId = (el.id && el.id !== 'content-container' && el.id !== 'page-viewport') ? el.id : null;

        if (elAbsLeft >= pageLeft - 2) {
            var map = collectNormalizedTextMap(el);
            if (map.text && map.text.length > 0) {
                return {
                    offset: baseOffset,
                    textAnchor: map.text.substring(0, Math.min(40, map.text.length)),
                    chapterId: chapterId
                };
            }
            if (!fallbackResult && (el.tagName === 'IMG' || (el.querySelector && el.querySelector('img')))) {
                fallbackResult = { offset: baseOffset, textAnchor: '', chapterId: chapterId };
            }
            continue;
        }

        var walker = document.createTreeWalker(el, NodeFilter.SHOW_TEXT, null, false);
        var tn;
        var accumRaw = 0;
        while ((tn = walker.nextNode())) {
            var pNode = tn.parentNode;
            var pTag = pNode && pNode.tagName ? pNode.tagName.toUpperCase() : '';
            if (pTag === 'SCRIPT' || pTag === 'STYLE') continue;
            var val = tn.nodeValue || '';
            var len = val.length;
            if (len === 0) continue;

            range.selectNodeContents(tn);
            var tnRects = range.getClientRects();
            var anyAfterStart = false;
            var anyBeforeEnd = false;
            for (var ri = 0; ri < tnRects.length; ri++) {
                var tr = tnRects[ri];
                var trL = (tr.left - vpRect.left) + scrollLeft;
                var trR = (tr.right - vpRect.left) + scrollLeft;
                if (trR > pageLeft + 2) anyAfterStart = true;
                if (trL < pageRight - 2) anyBeforeEnd = true;
            }
            if (!anyAfterStart) {
                accumRaw += len;
                continue;
            }
            if (!anyBeforeEnd) {
                break;
            }

            var bLo = 0, bHi = len - 1, foundIdx = -1;
            while (bLo <= bHi) {
                var bMid = (bLo + bHi) >> 1;
                range.setStart(tn, bMid);
                range.setEnd(tn, len);
                var sRects = range.getClientRects();
                if (!sRects || sRects.length === 0) {
                    bHi = bMid - 1;
                    continue;
                }
                var sAbsLeft = (sRects[0].left - vpRect.left) + scrollLeft;
                if (sAbsLeft >= pageLeft - 2) {
                    foundIdx = bMid;
                    bHi = bMid - 1;
                } else {
                    bLo = bMid + 1;
                }
            }

            if (foundIdx >= 0) {
                while (foundIdx < len && /\s/.test(val.charAt(foundIdx))) {
                    foundIdx++;
                }
                if (foundIdx < len) {
                    var snippetParts = [];
                    var tail = val.substring(foundIdx).replace(/\s+/g, ' ').trim();
                    if (tail) snippetParts.push(tail);
                    var curLen = tail.length;
                    var nextTn;
                    while (curLen < 40 && (nextTn = walker.nextNode())) {
                        var nTag = nextTn.parentNode && nextTn.parentNode.tagName ? nextTn.parentNode.tagName.toUpperCase() : '';
                        if (nTag === 'SCRIPT' || nTag === 'STYLE') continue;
                        var nTxt = (nextTn.nodeValue || '').replace(/\s+/g, ' ').trim();
                        if (nTxt) {
                            snippetParts.push(nTxt);
                            curLen += nTxt.length + 1;
                        }
                    }
                    var fullSnip = snippetParts.join(' ').trim();
                    return {
                        offset: baseOffset + accumRaw + foundIdx,
                        textAnchor: fullSnip.substring(0, Math.min(40, fullSnip.length)),
                        chapterId: chapterId
                    };
                }
            }
            accumRaw += len;
        }

        if (!fallbackResult && (el.tagName === 'IMG' || (el.querySelector && el.querySelector('img')))) {
            fallbackResult = { offset: baseOffset, textAnchor: '', chapterId: chapterId };
        }
    }

    if (fallbackResult) return fallbackResult;

    var allOffsetEls = document.querySelectorAll('[data-offset]');
    var bestOffset = 0;
    var minDiff = Infinity;
    for (var j = 0; j < allOffsetEls.length; j++) {
        var absX = getElementAbsLeft(allOffsetEls[j]);
        var pVal = parseInt(allOffsetEls[j].getAttribute('data-offset'), 10);
        if (isNaN(pVal) || pVal < 0) continue;
        if (absX >= pageLeft - 15 && absX < pageRight - 15) {
            return { offset: pVal, textAnchor: '', chapterId: allOffsetEls[j].id || null };
        }
        var diff = Math.abs(absX - pageLeft);
        if (diff < minDiff) {
            minDiff = diff;
            bestOffset = pVal;
        }
    }
    return { offset: bestOffset, textAnchor: '', chapterId: null };
}

function captureReadingAnchor(overridePageIndex) {
    var vw = getPageWidth();
    var totalWidth = getTotalWidth();
    var pageIndex = (overridePageIndex !== undefined && overridePageIndex !== null && overridePageIndex >= 0)
        ? overridePageIndex
        : currentLogicalPage;
    var sx = pageIndex * vw;
    var progress = (sx + vw / 2) / totalWidth;
    var posInfo = getFirstVisiblePositionOnPage(pageIndex);

    return {
        progress: progress,
        offset: posInfo.offset || 0,
        textAnchor: posInfo.textAnchor || "",
        chapterId: posInfo.chapterId || null,
        sx: sx
    };
}

function reportCurrentPosition(overridePageIndex) {
    try {
        if (!window.ReaderBridge) return;
        var pageIndex = (overridePageIndex !== undefined && overridePageIndex !== null && overridePageIndex >= 0)
            ? overridePageIndex
            : currentLogicalPage;
        var totalPages;
        var anchor;
        if (lastCleanMetrics && lastCleanMetrics.page === pageIndex) {
            totalPages = lastCleanMetrics.totalPages;
            anchor = lastCleanMetrics.anchor;
            lastCleanMetrics = null;
        } else {
            totalPages = getTotalPages();
            pageIndex = Math.max(0, Math.min(totalPages - 1, pageIndex));
            anchor = captureReadingAnchor(pageIndex);
        }
        currentLogicalPage = pageIndex;
        lastReadingAnchor = anchor;
        window.ReaderBridge.reportPosition(anchor.offset || 0, pageIndex, totalPages);
    } catch (e) {
        console.error("Error reporting position:", e);
    }
}

function cancelActiveAnimations() {
    if (animTimer) {
        clearTimeout(animTimer);
        animTimer = null;
    }
    if (scrollAnimFrame) {
        cancelAnimationFrame(scrollAnimFrame);
        scrollAnimFrame = null;
    }
    var vp = getViewport();
    if (vp) {
        vp.style.transition = 'none';
        vp.style.transform = 'none';
        vp.style.opacity = '1';
        vp.style.transformOrigin = 'center center';
    }
    var container = getContainer();
    if (container) {
        container.style.transition = 'none';
        container.style.opacity = '1';
    }
    var fx = getFxOverlay();
    if (fx) {
        fx.style.transition = 'none';
        fx.style.opacity = '0';
        fx.style.transform = 'none';
    }
}

function isPageBlank(pageIndex) {
    try {
        var container = getContainer();
        var children = container ? container.children : null;
        if (!children || children.length === 0) return false;
        var vw = getPageWidth();
        var vp = getViewport();
        var vpRect = vp ? vp.getBoundingClientRect() : { left: 0 };
        var scrollLeft = vp ? vp.scrollLeft : 0;
        var pageLeft = pageIndex * vw + 4;
        var pageRight = (pageIndex + 1) * vw - 4;

        var lo = 0, hi = children.length - 1, idx = children.length;
        while (lo <= hi) {
            var mid = (lo + hi) >> 1;
            var r = children[mid].getBoundingClientRect();
            var absRight = (r.right - vpRect.left) + scrollLeft;
            if (absRight > pageLeft) {
                idx = mid;
                hi = mid - 1;
            } else {
                lo = mid + 1;
            }
        }

        var startCheck = Math.max(0, idx - 2);
        var endCheck = Math.min(children.length - 1, idx + 3);
        for (var i = startCheck; i <= endCheck; i++) {
            var el = children[i];
            var r2 = el.getBoundingClientRect();
            if (r2.width <= 0 && r2.height <= 0) continue;
            var absL = (r2.left - vpRect.left) + scrollLeft;
            var absR = (r2.right - vpRect.left) + scrollLeft;
            if (absR > pageLeft && absL < pageRight) {
                var txt = (el.textContent || '').trim();
                if (txt.length > 0 || el.querySelector('img')) {
                    return false;
                }
            }
        }
        return true;
    } catch (e) {
        return false;
    }
}

function findNearestNonBlankPage(startPage, direction, totalPages) {
    var p = Math.max(0, Math.min(totalPages - 1, startPage));
    var step = direction < 0 ? -1 : 1;
    var guard = 0;
    while (guard < 6 && isPageBlank(p)) {
        var nextP = p + step;
        if (nextP < 0 || nextP >= totalPages) {
            var altP = p - step;
            if (altP >= 0 && altP < totalPages && !isPageBlank(altP)) {
                return altP;
            }
            break;
        }
        p = nextP;
        guard++;
    }
    return p;
}

function animateScrollLeft(vp, targetLeft, durationMs) {
    var startLeft = vp.scrollLeft;
    var diff = targetLeft - startLeft;
    if (Math.abs(diff) < 1 || durationMs <= 0) {
        vp.scrollLeft = targetLeft;
        return;
    }
    var startTime = performance.now ? performance.now() : Date.now();
    function step(now) {
        var currentNow = now || (performance.now ? performance.now() : Date.now());
        var elapsed = currentNow - startTime;
        var t = Math.min(1, elapsed / durationMs);
        var eased = 1 - Math.pow(1 - t, 3);
        vp.scrollLeft = startLeft + diff * eased;
        if (t < 1) {
            scrollAnimFrame = requestAnimationFrame(step);
        } else {
            vp.scrollLeft = targetLeft;
            scrollAnimFrame = null;
        }
    }
    scrollAnimFrame = requestAnimationFrame(step);
}

function applyPageScroll(pageIndex, instant, directionHint) {
    cancelActiveAnimations();
    syncViewportMetrics();
    var vw = getPageWidth();
    var totalPages = getTotalPages();
    var prevPage = currentLogicalPage;
    var dir = (directionHint !== undefined && directionHint !== 0)
        ? (directionHint > 0 ? 1 : -1)
        : (pageIndex >= prevPage ? 1 : -1);

    pageIndex = Math.max(0, Math.min(totalPages - 1, pageIndex));
    if (isPageBlank(pageIndex)) {
        pageIndex = findNearestNonBlankPage(pageIndex, dir, totalPages);
    }
    currentLogicalPage = pageIndex;

    var vp = getViewport();
    var fx = getFxOverlay();
    if (!vp) return;
    var mode = (currentAnimationMode || 'slide').toLowerCase();
    var maxScroll = Math.max(0, (totalPages - 1) * vw);
    var targetLeft = Math.max(0, Math.min(maxScroll, pageIndex * vw));

    lastCleanMetrics = {
        page: pageIndex,
        totalPages: totalPages,
        anchor: captureReadingAnchor(pageIndex)
    };

    if (instant || mode === 'none') {
        vp.scrollLeft = targetLeft;
        return;
    }

    if (mode === 'fade') {
        vp.style.transition = 'opacity 0.12s ease-out';
        vp.style.opacity = '0.05';
        animTimer = setTimeout(function() {
            vp.scrollLeft = targetLeft;
            requestAnimationFrame(function() {
                vp.style.transition = 'opacity 0.15s ease-in';
                vp.style.opacity = '1';
            });
        }, 115);
    } else if (mode === 'curl') {
        var origin = dir > 0 ? 'left center' : 'right center';
        var tiltOut = dir > 0 ? -16 : 16;
        var tiltIn = dir > 0 ? 10 : -10;
        vp.style.transformOrigin = origin;
        vp.style.transition = 'transform 0.13s ease-in, opacity 0.13s ease-in';
        vp.style.transform = 'perspective(1200px) rotateY(' + tiltOut + 'deg) scale(0.985)';
        vp.style.opacity = '0.82';

        if (fx) {
            fx.style.background = 'linear-gradient(90deg, rgba(0,0,0,0) 0%, rgba(0,0,0,0.20) 35%, rgba(255,255,255,0.14) 50%, rgba(0,0,0,0.34) 65%, rgba(0,0,0,0) 100%)';
            fx.style.transition = 'none';
            fx.style.opacity = '0.9';
            fx.style.transform = 'translate3d(' + (dir > 0 ? '70%' : '-70%') + ', 0, 0)';
            requestAnimationFrame(function() {
                fx.style.transition = 'transform 0.27s cubic-bezier(0.22, 1, 0.36, 1), opacity 0.27s ease-out';
                fx.style.transform = 'translate3d(' + (dir > 0 ? '-70%' : '70%') + ', 0, 0)';
                fx.style.opacity = '0';
            });
        }

        animTimer = setTimeout(function() {
            vp.scrollLeft = targetLeft;
            vp.style.transition = 'none';
            vp.style.transform = 'perspective(1200px) rotateY(' + tiltIn + 'deg) scale(0.99)';
            requestAnimationFrame(function() {
                vp.style.transition = 'transform 0.16s cubic-bezier(0.22, 1, 0.36, 1), opacity 0.16s ease-out';
                vp.style.transform = 'perspective(1200px) rotateY(0deg) scale(1)';
                vp.style.opacity = '1';
            });
        }, 125);
    } else if (mode === 'depth') {
        vp.style.transformOrigin = 'center center';
        if (dir > 0) {
            vp.style.transition = 'transform 0.12s ease-in, opacity 0.12s ease-in';
            vp.style.transform = 'scale(0.92)';
            vp.style.opacity = '0.45';
            animTimer = setTimeout(function() {
                vp.scrollLeft = targetLeft;
                vp.style.transition = 'none';
                vp.style.transform = 'translate3d(22%, 0, 0) scale(1)';
                vp.style.opacity = '0.85';
                requestAnimationFrame(function() {
                    vp.style.transition = 'transform 0.18s cubic-bezier(0.22, 1, 0.36, 1), opacity 0.18s ease-out';
                    vp.style.transform = 'translate3d(0, 0, 0) scale(1)';
                    vp.style.opacity = '1';
                });
            }, 115);
        } else {
            vp.style.transition = 'transform 0.12s ease-in, opacity 0.12s ease-in';
            vp.style.transform = 'translate3d(22%, 0, 0)';
            vp.style.opacity = '0.45';
            animTimer = setTimeout(function() {
                vp.scrollLeft = targetLeft;
                vp.style.transition = 'none';
                vp.style.transform = 'scale(0.92)';
                vp.style.opacity = '0.7';
                requestAnimationFrame(function() {
                    vp.style.transition = 'transform 0.18s cubic-bezier(0.22, 1, 0.36, 1), opacity 0.18s ease-out';
                    vp.style.transform = 'scale(1)';
                    vp.style.opacity = '1';
                });
            }, 115);
        }
    } else if (mode === 'zoom') {
        vp.style.transformOrigin = 'center center';
        vp.style.transition = 'transform 0.12s ease-in, opacity 0.12s ease-in';
        vp.style.transform = 'scale(0.86)';
        vp.style.opacity = '0.25';
        animTimer = setTimeout(function() {
            vp.scrollLeft = targetLeft;
            vp.style.transition = 'none';
            vp.style.transform = 'scale(0.90)';
            requestAnimationFrame(function() {
                vp.style.transition = 'transform 0.17s cubic-bezier(0.22, 1, 0.36, 1), opacity 0.17s ease-out';
                vp.style.transform = 'scale(1)';
                vp.style.opacity = '1';
            });
        }, 115);
    } else {
        animateScrollLeft(vp, targetLeft, 190);
    }
}

window.onSwipeDrag = function(deltaX) {
    var vp = getViewport();
    if (!vp) return;
    lastCleanMetrics = null;
    cancelActiveAnimations();
    var vw = getPageWidth();
    var totalPages = getTotalPages();
    var base = currentLogicalPage * vw;
    var effectiveDelta = deltaX;
    if ((currentLogicalPage <= 0 && deltaX > 0) || (currentLogicalPage >= totalPages - 1 && deltaX < 0)) {
        effectiveDelta = deltaX * 0.2;
    }
    var maxScroll = Math.max(0, (totalPages - 1) * vw);
    var target = Math.max(0, Math.min(maxScroll, base - effectiveDelta));
    vp.scrollLeft = target;
};

window.snapCurrentPage = function() {
    applyPageScroll(currentLogicalPage, false, 0);
};

function getRangeCharAbsLeft(node, offset) {
    if (!node || node.nodeType !== 3) return null;
    var val = node.nodeValue || '';
    if (!val.length) return null;
    var vp = getViewport();
    var vpRect = vp ? vp.getBoundingClientRect() : { left: 0 };
    var scrollLeft = vp ? vp.scrollLeft : 0;
    var safeOff = Math.max(0, Math.min(val.length - 1, offset));
    var r = document.createRange();
    r.setStart(node, safeOff);
    r.setEnd(node, Math.min(val.length, safeOff + 1));
    var rects = r.getClientRects();
    if (rects && rects.length > 0) {
        return (rects[0].left - vpRect.left) + scrollLeft;
    }
    if (safeOff + 1 < val.length) {
        r.setStart(node, safeOff);
        r.setEnd(node, val.length);
        rects = r.getClientRects();
        if (rects && rects.length > 0) {
            return (rects[0].left - vpRect.left) + scrollLeft;
        }
    }
    return null;
}

function getOffsetAbsLeftInElement(el, innerOffset) {
    if (!el) return null;
    var vp = getViewport();
    var vpRect = vp ? vp.getBoundingClientRect() : { left: 0 };
    var scrollLeft = vp ? vp.scrollLeft : 0;

    if (innerOffset <= 0) {
        var elRects0 = el.getClientRects ? el.getClientRects() : null;
        if (elRects0 && elRects0.length > 0) {
            return (elRects0[0].left - vpRect.left) + scrollLeft;
        }
        return getElementAbsLeft(el);
    }

    var walker = document.createTreeWalker(el, NodeFilter.SHOW_TEXT, null, false);
    var tn;
    var accum = 0;
    var lastValidNode = null;
    var lastValidLen = 0;
    var needNextVisible = false;

    while ((tn = walker.nextNode())) {
        var pNode = tn.parentNode;
        var pTag = pNode && pNode.tagName ? pNode.tagName.toUpperCase() : '';
        if (pTag === 'SCRIPT' || pTag === 'STYLE') continue;
        var val = tn.nodeValue || '';
        var len = val.length;
        if (len === 0) continue;
        lastValidNode = tn;
        lastValidLen = len;

        if (needNextVisible) {
            for (var nIdx = 0; nIdx < len; nIdx++) {
                var absNext = getRangeCharAbsLeft(tn, nIdx);
                if (absNext !== null) return absNext;
            }
            accum += len;
            continue;
        }

        if (innerOffset < accum + len) {
            var localOff = Math.max(0, innerOffset - accum);
            for (var cIdx = localOff; cIdx < len; cIdx++) {
                var absHere = getRangeCharAbsLeft(tn, cIdx);
                if (absHere !== null) return absHere;
            }
            needNextVisible = true;
        }
        accum += len;
    }

    if (lastValidNode && lastValidLen > 0) {
        for (var backIdx = lastValidLen - 1; backIdx >= 0; backIdx--) {
            var absEnd = getRangeCharAbsLeft(lastValidNode, backIdx);
            if (absEnd !== null) return absEnd;
        }
    }
    var elRects = el.getClientRects ? el.getClientRects() : null;
    if (elRects && elRects.length > 0) {
        var lastR = elRects[elRects.length - 1];
        return (lastR.left - vpRect.left) + scrollLeft;
    }
    return getElementAbsLeft(el);
}

function getBlockDataOffset(el) {
    if (!el || !el.getAttribute) return -1;
    var attr = el.getAttribute('data-offset');
    if (attr !== null) {
        var v = parseInt(attr, 10);
        if (!isNaN(v) && v >= 0) return v;
    }
    var sub = el.querySelector ? el.querySelector('[data-offset]') : null;
    if (sub) {
        var sv = parseInt(sub.getAttribute('data-offset'), 10);
        if (!isNaN(sv) && sv >= 0) return sv;
    }
    return -1;
}

function restorePositionFromAnchor(anchor) {
    var vw = getPageWidth();
    if (vw <= 0) vw = 360;
    var totalWidth = getTotalWidth();
    var totalPages = getTotalPages();

    var targetPage = 0;
    var found = false;

    if (anchor && anchor.textAnchor && anchor.textAnchor.length >= 5) {
        var allTextEls = document.querySelectorAll('#content-container p, #content-container h1, #content-container h2, #content-container h3, #content-container h4, #content-container h5, #content-container h6, #content-container blockquote, #content-container li');
        var hasTargetOffset = typeof anchor.offset === 'number' && anchor.offset > 0;
        var bestEl = null;
        var bestOffDist = Infinity;

        for (var i = 0; i < allTextEls.length; i++) {
            var txt = (allTextEls[i].textContent || '')
                .replace(/[\u00AD\u200B\u200C\u200D\uFEFF]/g, '')
                .replace(/\s+/g, ' ')
                .trim();
            if (txt.indexOf(anchor.textAnchor) !== -1) {
                if (!hasTargetOffset) {
                    bestEl = allTextEls[i];
                    break;
                }
                var bOff = getBlockDataOffset(allTextEls[i]);
                var dist = bOff >= 0 ? Math.abs(bOff - anchor.offset) : Infinity;
                if (!bestEl || dist < bestOffDist) {
                    bestEl = allTextEls[i];
                    bestOffDist = dist;
                }
            }
        }
        if (!bestEl) {
            var shortAnchor = anchor.textAnchor.substring(0, 15);
            for (var j = 0; j < allTextEls.length; j++) {
                var txt2 = (allTextEls[j].textContent || '')
                    .replace(/[\u00AD\u200B\u200C\u200D\uFEFF]/g, '')
                    .replace(/\s+/g, ' ')
                    .trim();
                if (txt2.indexOf(shortAnchor) !== -1) {
                    if (!hasTargetOffset) {
                        bestEl = allTextEls[j];
                        break;
                    }
                    var bOff2 = getBlockDataOffset(allTextEls[j]);
                    var dist2 = bOff2 >= 0 ? Math.abs(bOff2 - anchor.offset) : Infinity;
                    if (!bestEl || dist2 < bestOffDist) {
                        bestEl = allTextEls[j];
                        bestOffDist = dist2;
                    }
                }
            }
        }
        if (bestEl) {
            var map = collectNormalizedTextMap(bestEl);
            var span = findSnippetSpanInMap(map, anchor.textAnchor);
            if (!span && anchor.textAnchor.length > 15) {
                span = findSnippetSpanInMap(map, anchor.textAnchor.substring(0, 15));
            }
            var absLeftSpan = null;
            if (span && map.nodes && span.start < map.nodes.length) {
                var spanLimit = Math.min(map.nodes.length, span.start + 12);
                for (var si = span.start; si < spanLimit; si++) {
                    absLeftSpan = getRangeCharAbsLeft(map.nodes[si], map.offsets[si]);
                    if (absLeftSpan !== null) break;
                }
            }
            if (absLeftSpan !== null) {
                targetPage = Math.floor((absLeftSpan + 5) / vw);
                found = true;
            } else if (!hasTargetOffset) {
                var absLeft = getElementAbsLeft(bestEl);
                targetPage = Math.floor((absLeft + 5) / vw);
                found = true;
            }
        }
    }

    if (!found && anchor && anchor.offset > 0) {
        var allEls = document.querySelectorAll('[data-offset]');
        var bestElOff = null;
        var bestOffVal = -1;
        for (var k = 0; k < allEls.length; k++) {
            var off = parseInt(allEls[k].getAttribute('data-offset'), 10);
            if (isNaN(off) || off < 0) continue;
            if (off <= anchor.offset && off >= bestOffVal) {
                bestOffVal = off;
                bestElOff = allEls[k];
            }
        }
        if (!bestElOff && allEls.length > 0) {
            bestElOff = allEls[0];
            bestOffVal = parseInt(bestElOff.getAttribute('data-offset'), 10) || 0;
        }
        if (bestElOff) {
            var innerOffset = Math.max(0, anchor.offset - bestOffVal);
            var absLeft2 = getOffsetAbsLeftInElement(bestElOff, innerOffset);
            if (absLeft2 === null) {
                absLeft2 = getElementAbsLeft(bestElOff);
            }
            targetPage = Math.floor((absLeft2 + 5) / vw);
            found = true;
        }
    }

    if (!found && anchor && anchor.chapterId) {
        var chapEl = document.getElementById(anchor.chapterId);
        if (chapEl) {
            var absLeft3 = getElementAbsLeft(chapEl);
            targetPage = Math.floor((absLeft3 + 5) / vw);
            found = true;
        }
    }

    if (!found && anchor && typeof anchor.progress === 'number' && anchor.progress > 0) {
        var progressX = (anchor.progress * totalWidth) - (vw / 2);
        targetPage = Math.round(progressX / vw);
        found = true;
    }

    awaitingTargetOffsetScroll = false;
    targetPage = Math.max(0, Math.min(totalPages - 1, targetPage));
    applyPageScroll(targetPage, true);
    reportCurrentPosition(targetPage);
}

window.scrollToPage = function(pageIndex) {
    awaitingTargetOffsetScroll = false;
    cancelPendingStyleReflow();
    pendingStyleAnchor = null;
    applyPageScroll(pageIndex, true);
    reportCurrentPosition(currentLogicalPage);
};

window.scrollToOffset = function(targetOffset) {
    if (targetOffset === null || targetOffset === undefined) return;
    awaitingTargetOffsetScroll = true;
    cancelPendingStyleReflow();
    pendingStyleAnchor = null;
    var anchor = (lastReadingAnchor && lastReadingAnchor.offset === targetOffset)
        ? lastReadingAnchor
        : { offset: targetOffset, progress: 0, textAnchor: '' };

    requestAnimationFrame(function() {
        requestAnimationFrame(function() {
            restorePositionFromAnchor(anchor);
        });
    });
};

function resolveFontStackJs(fontFamily) {
    if (typeof window.__NR_RESOLVE_FONT_STACK__ === 'function') return window.__NR_RESOLVE_FONT_STACK__(fontFamily);
    return "Georgia, 'Noto Serif', 'Droid Serif', serif";
}

function isVariableSansJs(fontFamily) {
    var f = (fontFamily || '').trim().toLowerCase();
    return (f === 'roboto' || f === 'roboto condensed' || f === 'sans-serif-condensed' || f === 'sansserif' || f === 'sans-serif' || f === 'default' || f === 'monospace' || f === 'jetbrains mono' || f === 'jetbrains_mono');
}

function computeWeightCssJs(fontFamily, rawWeight) {
    var w = Math.max(100, Math.min(900, Math.round(Number(rawWeight) || 400)));
    if (isVariableSansJs(fontFamily)) {
        return 'font-weight: ' + w + ' !important; font-variation-settings: "wght" ' + w + ' !important; -webkit-text-stroke: 0px transparent !important;';
    }
    if (w <= 400) {
        return 'font-weight: ' + w + ' !important; font-variation-settings: "wght" ' + w + ' !important; -webkit-text-stroke: 0px transparent !important; paint-order: stroke fill !important;';
    } else if (w < 700) {
        var strokeEm = (((w - 400) / 300) * 0.052).toFixed(4);
        return 'font-weight: 400 !important; font-variation-settings: "wght" ' + w + ' !important; -webkit-text-stroke: ' + strokeEm + 'em currentColor !important; paint-order: stroke fill !important;';
    } else {
        var extraStrokeEm = (((w - 700) / 200) * 0.032).toFixed(4);
        var strokeDecl = (w > 700) ? (extraStrokeEm + 'em currentColor') : '0px transparent';
        return 'font-weight: 700 !important; font-variation-settings: "wght" ' + w + ' !important; -webkit-text-stroke: ' + strokeDecl + ' !important; paint-order: stroke fill !important;';
    }
}

function computeBoldWeightCssJs(fontFamily, rawWeight) {
    var w = Math.max(100, Math.min(900, Math.round(Number(rawWeight) || 400)));
    if (isVariableSansJs(fontFamily)) {
        var boldW = (w >= 700) ? Math.min(900, w + 100) : 700;
        return 'font-weight: ' + boldW + ' !important; font-variation-settings: "wght" ' + boldW + ' !important; -webkit-text-stroke: 0px transparent !important;';
    }
    if (w <= 700) {
        return 'font-weight: 700 !important; font-variation-settings: "wght" 700 !important; -webkit-text-stroke: 0px transparent !important; paint-order: stroke fill !important;';
    }
    var boldWSerif = Math.min(900, w + 100);
    var boldStrokeEm = Math.min(0.052, (((w - 700) / 200) * 0.032) + 0.016).toFixed(4);
    return 'font-weight: 700 !important; font-variation-settings: "wght" ' + boldWSerif + ' !important; -webkit-text-stroke: ' + boldStrokeEm + 'em currentColor !important; paint-order: stroke fill !important;';
}

window.updateStyles = function(fontFamily, fontSize, fontWeight, lineHeight, textColor, bgColor, isHyphenation, topPaddingDp, bottomPaddingDp, leftPaddingDp, rightPaddingDp, textAlignment, paragraphIndentDp, letterSpacingEm, wordSpacingEm) {
    lastCleanMetrics = null;
    cancelActiveAnimations();
    if (!pendingStyleAnchor) {
        pendingStyleAnchor = captureReadingAnchor();
    }
    cancelPendingStyleReflow();

    var styleEl = document.getElementById('dynamic-reader-styles');
    if (!styleEl) {
        styleEl = document.createElement('style');
        styleEl.id = 'dynamic-reader-styles';
        document.head.appendChild(styleEl);
    }
    var fontStack = resolveFontStackJs(fontFamily);
    var weightCss = computeWeightCssJs(fontFamily, fontWeight);
    var boldWeightCss = computeBoldWeightCssJs(fontFamily, fontWeight);
    var safeAlign = (textAlignment === 'left' || textAlignment === 'center' || textAlignment === 'right') ? textAlignment : 'justify';
    var rawIndent = (typeof paragraphIndentDp === 'number' && isFinite(paragraphIndentDp)) ? Math.max(0, Math.min(48, paragraphIndentDp)) : 12;
    var safeIndent = (safeAlign === 'center') ? 0 : rawIndent;
    var safeLs = (typeof letterSpacingEm === 'number' && isFinite(letterSpacingEm)) ? Math.max(-0.05, Math.min(0.25, letterSpacingEm)) : 0;
    var safeWs = (typeof wordSpacingEm === 'number' && isFinite(wordSpacingEm)) ? Math.max(-0.10, Math.min(0.60, wordSpacingEm)) : 0;
    var isDarkNow = isDarkHexJs(bgColor);
    var ttsBgNow = window.__nrTtsBg || (isDarkNow ? 'rgba(229, 192, 123, 0.28)' : 'rgba(229, 192, 123, 0.42)');
    var ttsOutlineNow = window.__nrTtsOutline || (isDarkNow ? 'rgba(229, 192, 123, 0.22)' : 'rgba(184, 134, 45, 0.26)');
    styleEl.innerHTML =
        'html { background-color: ' + bgColor + ' !important; color: ' + textColor + ' !important; } ' +
        'body { font-family: ' + fontStack + ' !important; font-size: ' + fontSize + 'px !important; ' + weightCss + ' line-height: ' + lineHeight + ' !important; background-color: ' + bgColor + ' !important; color: ' + textColor + ' !important; } ' +
        '#page-viewport { top: ' + topPaddingDp + 'px !important; height: calc(100vh - ' + topPaddingDp + 'px - ' + bottomPaddingDp + 'px) !important; } ' +
        'p, h1, h2, h3, h4, h5, h6, blockquote, ul, ol, div { padding-left: ' + leftPaddingDp + 'px !important; padding-right: ' + rightPaddingDp + 'px !important; letter-spacing: ' + safeLs.toFixed(3) + 'em !important; word-spacing: ' + safeWs.toFixed(3) + 'em !important; hyphens: ' + (isHyphenation ? 'auto' : 'none') + ' !important; -webkit-hyphens: ' + (isHyphenation ? 'auto' : 'none') + ' !important; } ' +
        'blockquote { padding-left: ' + (leftPaddingDp + 8) + 'px !important; padding-right: ' + rightPaddingDp + 'px !important; } ' +
        'p, blockquote, ul, ol, li { text-align: ' + safeAlign + ' !important; text-indent: ' + safeIndent + 'px !important; } ' +
        '#page-viewport, #content-container { padding-left: 0 !important; padding-right: 0 !important; text-indent: 0 !important; } ' +
        'img.book-illustration, figure.book-illustration { text-indent: 0 !important; text-align: center !important; } ' +
        'p, h1, h2, h3, h4, h5, h6, blockquote, ul, ol, li, div, span { color: ' + textColor + ' !important; } ' +
        'mark.nr-tts-active { background-color: ' + ttsBgNow + ' !important; color: inherit !important; box-shadow: 0 0 0 1px ' + ttsOutlineNow + ' !important; } ' +
        'mark.nr-search-active { background-color: rgba(229, 192, 123, 0.44) !important; color: inherit !important; box-shadow: 0 0 0 1.5px rgba(229, 192, 123, 0.85) !important; } ' +
        'h1, h2, h3, h4, h5, h6, .chapter-title, .prologue-title, .annotation-title { text-align: center !important; text-indent: 0 !important; } ' +
        'h1, h2, h3, h4, h5, h6, .chapter-title, .prologue-title, .annotation-title, b, strong { ' + boldWeightCss + ' } ' +
        'code, sup, sub, a.footnote-ref, a.footnote-ref *, .footnote-ref, .note { -webkit-text-stroke: 0px transparent !important; } ' +
        'img { max-width: calc(100% - ' + (leftPaddingDp + rightPaddingDp) + 'px) !important; max-height: calc(100vh - ' + (topPaddingDp + bottomPaddingDp + 28) + 'px) !important; } ' +
        'a.footnote-ref, a.footnote-ref *, .footnote-ref, .note { color: ' + (isDarkNow ? '#E5C07B' : '#B47218') + ' !important; background-color: ' + (isDarkNow ? 'rgba(229,192,123,0.12)' : 'rgba(180,114,24,0.10)') + ' !important; text-decoration: underline !important; }';

    if (document.fonts && document.fonts.ready) {
        document.fonts.ready.then(function() {
            syncViewportMetrics();
        });
    }

    styleReflowRaf1 = requestAnimationFrame(function() {
        styleReflowRaf1 = null;
        syncViewportMetrics();
        styleReflowRaf2 = requestAnimationFrame(function() {
            styleReflowRaf2 = null;
            syncViewportMetrics();
            var anchorToRestore = pendingStyleAnchor;
            pendingStyleAnchor = null;
            if (anchorToRestore) {
                restorePositionFromAnchor(anchorToRestore);
            }
        });
    });
};

window.nextPage = function() {
    if (window.clearTextSelection) window.clearTextSelection();
    syncViewportMetrics();
    var totalPages = getTotalPages();
    var prevPage = currentLogicalPage;
    var turned = false;
    if (currentLogicalPage < totalPages - 1) {
        var target = findNearestNonBlankPage(currentLogicalPage + 1, 1, totalPages);
        turned = target !== prevPage;
        applyPageScroll(target, false, 1);
    } else {
        applyPageScroll(currentLogicalPage, false, 1);
    }
    reportCurrentPosition(currentLogicalPage);
    return turned;
};

window.prevPage = function() {
    if (window.clearTextSelection) window.clearTextSelection();
    syncViewportMetrics();
    var totalPages = getTotalPages();
    var prevPage = currentLogicalPage;
    var turned = false;
    if (currentLogicalPage > 0) {
        var target = findNearestNonBlankPage(currentLogicalPage - 1, -1, totalPages);
        turned = target !== prevPage;
        applyPageScroll(target, false, -1);
    } else {
        applyPageScroll(0, false, -1);
    }
    reportCurrentPosition(currentLogicalPage);
    return turned;
};

window.addEventListener('resize', function() {
    if (window.clearTextSelection) window.clearTextSelection();
    lastCleanMetrics = null;
    syncViewportMetrics();
    if (awaitingTargetOffsetScroll) {
        return;
    }
    applyPageScroll(currentLogicalPage, true);
    reportCurrentPosition(currentLogicalPage);
});

var WORD_CHAR_RE = /[A-Za-z0-9\u00C0-\u024F\u0400-\u04FF\u0500-\u052F]/;
var selAnchorRange = null;
var selCurrentRange = null;
var selStartEdgeRange = null;
var selEndEdgeRange = null;
var selOverlayEls = null;

function isWordChar(ch) {
    return !!ch && WORD_CHAR_RE.test(ch);
}

function isInternalJoinChar(text, idx) {
    var ch = text.charAt(idx);
    if (ch !== '-' && ch !== "'" && ch !== '\u2019' && ch !== '\u2010') return false;
    return idx > 0 && idx + 1 < text.length && isWordChar(text.charAt(idx - 1)) && isWordChar(text.charAt(idx + 1));
}

function getCaretAtPoint(cssX, cssY) {
    try {
        if (document.caretRangeFromPoint) {
            var r = document.caretRangeFromPoint(cssX, cssY);
            if (r && r.startContainer) {
                return { node: r.startContainer, offset: r.startOffset };
            }
        } else if (document.caretPositionFromPoint) {
            var p = document.caretPositionFromPoint(cssX, cssY);
            if (p && p.offsetNode) {
                return { node: p.offsetNode, offset: p.offset };
            }
        }
    } catch (e) {}
    return null;
}

function expandToWordRangeInTextNode(textNode, offset) {
    if (!textNode || textNode.nodeType !== 3) return null;
    var text = textNode.nodeValue || '';
    if (!text.length) return null;

    var idx = Math.max(0, Math.min(text.length - 1, offset));
    if (!isWordChar(text.charAt(idx))) {
        if (offset > 0 && isWordChar(text.charAt(offset - 1))) {
            idx = offset - 1;
        } else if (idx + 1 < text.length && isWordChar(text.charAt(idx + 1))) {
            idx = idx + 1;
        } else if (idx - 1 >= 0 && isWordChar(text.charAt(idx - 1))) {
            idx = idx - 1;
        } else {
            return null;
        }
    }

    var start = idx;
    while (start > 0 && (isWordChar(text.charAt(start - 1)) || isInternalJoinChar(text, start - 1))) {
        start--;
    }
    var end = idx + 1;
    while (end < text.length && (isWordChar(text.charAt(end)) || isInternalJoinChar(text, end))) {
        end++;
    }
    if (end <= start) return null;

    var range = document.createRange();
    range.setStart(textNode, start);
    range.setEnd(textNode, end);
    return range;
}

function getWordRangeAtCssPoint(cssX, cssY) {
    var probes = [
        [0, 0], [-6, 0], [6, 0], [0, -6], [0, 6],
        [-12, 0], [12, 0], [0, -10], [0, 10]
    ];
    for (var i = 0; i < probes.length; i++) {
        var caret = getCaretAtPoint(cssX + probes[i][0], cssY + probes[i][1]);
        if (!caret || !caret.node) continue;
        if (caret.node.nodeType === 3) {
            var r = expandToWordRangeInTextNode(caret.node, caret.offset);
            if (r) return r;
        }
    }
    return null;
}

function cleanSelectedText(raw) {
    if (!raw) return '';
    return String(raw)
        .replace(/[\r\n\t]+/g, ' ')
        .replace(/\s+/g, ' ')
        .trim();
}

function ensureSelectionOverlay() {
    if (selOverlayEls && selOverlayEls.root && selOverlayEls.root.parentNode) {
        return selOverlayEls;
    }
    var root = document.createElement('div');
    root.id = 'nr-sel-overlay';

    var edgeGlowLeft = document.createElement('div');
    edgeGlowLeft.id = 'nr-sel-edge-glow-left';
    var edgeGlowRight = document.createElement('div');
    edgeGlowRight.id = 'nr-sel-edge-glow-right';

    var startEdge = document.createElement('div');
    startEdge.className = 'nr-sel-edge';
    var endEdge = document.createElement('div');
    endEdge.className = 'nr-sel-edge';

    var startHandle = document.createElement('div');
    startHandle.className = 'nr-sel-handle start';
    var endHandle = document.createElement('div');
    endHandle.className = 'nr-sel-handle end';

    var bar = document.createElement('div');
    bar.id = 'nr-sel-bar';

    var btnDone = document.createElement('div');
    btnDone.id = 'nr-sel-btn-done';
    btnDone.className = 'nr-sel-btn';
    btnDone.textContent = '\u0413\u043E\u0442\u043E\u0432\u043E';

    var btnClose = document.createElement('div');
    btnClose.id = 'nr-sel-btn-close';
    btnClose.className = 'nr-sel-btn';
    btnClose.textContent = '\u2715';

    bar.appendChild(btnDone);
    bar.appendChild(btnClose);

    root.appendChild(startEdge);
    root.appendChild(endEdge);
    root.appendChild(startHandle);
    root.appendChild(endHandle);
    root.appendChild(bar);
    document.body.appendChild(edgeGlowLeft);
    document.body.appendChild(edgeGlowRight);
    document.body.appendChild(root);

    selOverlayEls = {
        root: root,
        edgeGlowLeft: edgeGlowLeft,
        edgeGlowRight: edgeGlowRight,
        startEdge: startEdge,
        endEdge: endEdge,
        startHandle: startHandle,
        endHandle: endHandle,
        bar: bar,
        btnDone: btnDone,
        btnClose: btnClose
    };
    return selOverlayEls;
}

function hideSelectionOverlay() {
    if (selOverlayEls && selOverlayEls.root) {
        selOverlayEls.root.style.display = 'none';
        selOverlayEls.bar.style.display = 'none';
        selOverlayEls.startHandle.classList.remove('dragging');
        selOverlayEls.endHandle.classList.remove('dragging');
        if (selOverlayEls.edgeGlowLeft) selOverlayEls.edgeGlowLeft.classList.remove('active');
        if (selOverlayEls.edgeGlowRight) selOverlayEls.edgeGlowRight.classList.remove('active');
    }
}

function getVisibleRangeRects(range) {
    var out = [];
    if (!range) return out;
    var rects = range.getClientRects();
    for (var i = 0; i < rects.length; i++) {
        var r = rects[i];
        if (r && (r.width > 0.5 || r.height > 0.5) && r.height > 1) {
            out.push(r);
        }
    }
    if (!out.length) {
        var br = range.getBoundingClientRect();
        if (br && (br.width > 0.5 || br.height > 0.5)) {
            out.push(br);
        }
    }
    return out;
}

function emptySelectionJson() {
    return JSON.stringify({ active: false, text: '' });
}

function normRect(r, vw, vh) {
    return {
        l: Math.max(0, Math.min(1, r.left / vw)),
        t: Math.max(0, Math.min(1, r.top / vh)),
        r: Math.max(0, Math.min(1, r.right / vw)),
        b: Math.max(0, Math.min(1, r.bottom / vh))
    };
}

function renderSelectionOverlay(showBar, draggingWhich) {
    if (!selCurrentRange) {
        hideSelectionOverlay();
        return emptySelectionJson();
    }
    var vw = Math.max(1, window.innerWidth);
    var vh = Math.max(1, window.innerHeight);
    var rects = getVisibleRangeRects(selCurrentRange);
    var text = cleanSelectedText(selCurrentRange.toString());
    if (!rects.length || !text.length) {
        hideSelectionOverlay();
        return emptySelectionJson();
    }

    var firstRect = rects[0];
    var lastRect = rects[rects.length - 1];
    var visibleRects = [];
    for (var vi = 0; vi < rects.length; vi++) {
        var vr = rects[vi];
        if (vr.right > 0 && vr.left < vw && vr.bottom > 0 && vr.top < vh) {
            visibleRects.push(vr);
        }
    }
    var firstVisible = visibleRects.length ? visibleRects[0] : firstRect;
    var lastVisible = visibleRects.length ? visibleRects[visibleRects.length - 1] : lastRect;
    var startOnScreen = firstRect.right > 0 && firstRect.left < vw && firstRect.bottom > 0 && firstRect.top < vh;
    var endOnScreen = lastRect.right > 0 && lastRect.left < vw && lastRect.bottom > 0 && lastRect.top < vh;

    var handleSize = 22;
    var els = ensureSelectionOverlay();
    els.root.style.display = 'block';
    els.btnDone.textContent = text.length > 40
        ? ('\u0413\u043E\u0442\u043E\u0432\u043E \u00B7 ' + text.length)
        : '\u0413\u043E\u0442\u043E\u0432\u043E';

    var startObj = null;
    if (startOnScreen) {
        els.startEdge.style.display = 'block';
        els.startHandle.style.display = 'block';
        els.startEdge.style.left = (firstRect.left - 1) + 'px';
        els.startEdge.style.top = firstRect.top + 'px';
        els.startEdge.style.height = Math.max(14, firstRect.height) + 'px';

        // Position start teardrop tip at (firstRect.left, firstRect.bottom)
        var startLeft = Math.max(2, Math.min(vw - handleSize - 2, firstRect.left - handleSize));
        var startTop = Math.max(2, Math.min(vh - handleSize - 2, firstRect.bottom + 1));
        els.startHandle.style.left = startLeft + 'px';
        els.startHandle.style.top = startTop + 'px';
        els.startHandle.classList.toggle('dragging', draggingWhich === 'start');
        startObj = {
            x: Math.max(0, Math.min(1, (startLeft + handleSize * 0.5) / vw)),
            y: Math.max(0, Math.min(1, (startTop + handleSize * 0.5) / vh))
        };
    } else {
        els.startEdge.style.display = 'none';
        els.startHandle.style.display = 'none';
    }

    var endObj = null;
    if (endOnScreen) {
        els.endEdge.style.display = 'block';
        els.endHandle.style.display = 'block';
        els.endEdge.style.left = (lastRect.right - 1) + 'px';
        els.endEdge.style.top = lastRect.top + 'px';
        els.endEdge.style.height = Math.max(14, lastRect.height) + 'px';

        // Position end teardrop tip at (lastRect.right, lastRect.bottom)
        var endLeft = Math.max(2, Math.min(vw - handleSize - 2, lastRect.right));
        var endTop = Math.max(2, Math.min(vh - handleSize - 2, lastRect.bottom + 1));
        els.endHandle.style.left = endLeft + 'px';
        els.endHandle.style.top = endTop + 'px';
        els.endHandle.classList.toggle('dragging', draggingWhich === 'end');
        endObj = {
            x: Math.max(0, Math.min(1, (endLeft + handleSize * 0.5) / vw)),
            y: Math.max(0, Math.min(1, (endTop + handleSize * 0.5) / vh))
        };
    } else {
        els.endEdge.style.display = 'none';
        els.endHandle.style.display = 'none';
    }

    var barObj = null;
    var doneObj = null;
    var closeObj = null;

    if (showBar) {
        els.bar.style.display = 'inline-flex';
        var barRectMeasure = els.bar.getBoundingClientRect();
        var barW = barRectMeasure.width || 132;
        var barH = barRectMeasure.height || 38;
        var centerX = (firstVisible.left + lastVisible.right) / 2;
        if (Math.abs(lastVisible.top - firstVisible.top) > 4 || !visibleRects.length) {
            centerX = vw / 2;
        }
        var barLeft = Math.max(12, Math.min(vw - barW - 12, centerX - barW / 2));
        var barTop = visibleRects.length
            ? (firstVisible.top - barH - 14)
            : (vh * 0.5 - barH * 0.5);
        if (barTop < 12 && visibleRects.length) {
            barTop = lastVisible.bottom + handleSize + 12;
        }
        barTop = Math.max(12, Math.min(vh - barH - 12, barTop));
        els.bar.style.left = barLeft + 'px';
        els.bar.style.top = barTop + 'px';

        barObj = normRect(els.bar.getBoundingClientRect(), vw, vh);
        doneObj = normRect(els.btnDone.getBoundingClientRect(), vw, vh);
        closeObj = normRect(els.btnClose.getBoundingClientRect(), vw, vh);
    } else {
        els.bar.style.display = 'none';
    }

    return JSON.stringify({
        active: true,
        text: text,
        charCount: text.length,
        start: startObj,
        end: endObj,
        bar: barObj,
        btnDone: doneObj,
        btnClose: closeObj
    });
}

function makeBoundaryRange(container, offset) {
    var r = document.createRange();
    r.setStart(container, offset);
    r.setEnd(container, offset);
    return r;
}

function applyCombinedRange(fixedRange, focusRange, showBar, draggingWhich) {
    if (!fixedRange || !focusRange) {
        return renderSelectionOverlay(showBar, draggingWhich);
    }
    var combined = document.createRange();
    var focusStartsBeforeFixed = focusRange.compareBoundaryPoints(Range.START_TO_START, fixedRange) < 0;
    if (focusStartsBeforeFixed) {
        combined.setStart(focusRange.startContainer, focusRange.startOffset);
        combined.setEnd(fixedRange.endContainer, fixedRange.endOffset);
    } else {
        var focusEndsAfterFixed = focusRange.compareBoundaryPoints(Range.END_TO_END, fixedRange) > 0;
        if (focusEndsAfterFixed) {
            combined.setStart(fixedRange.startContainer, fixedRange.startOffset);
            combined.setEnd(focusRange.endContainer, focusRange.endOffset);
        } else {
            combined.setStart(fixedRange.startContainer, fixedRange.startOffset);
            combined.setEnd(fixedRange.endContainer, fixedRange.endOffset);
        }
    }
    if (cleanSelectedText(combined.toString()).length === 0) {
        return renderSelectionOverlay(showBar, draggingWhich);
    }
    selCurrentRange = combined;
    var sel = window.getSelection();
    if (sel) {
        sel.removeAllRanges();
        sel.addRange(combined);
    }
    return renderSelectionOverlay(showBar, draggingWhich);
}

window.clearTextSelection = function() {
    selAnchorRange = null;
    selCurrentRange = null;
    selStartEdgeRange = null;
    selEndEdgeRange = null;
    hideSelectionOverlay();
    try {
        var sel = window.getSelection();
        if (sel) sel.removeAllRanges();
    } catch (e) {}
    return emptySelectionJson();
};

window.selectWordAtPoint = function(xNorm, yNorm) {
    try {
        var cssX = Math.max(0, Math.min(window.innerWidth, xNorm * window.innerWidth));
        var cssY = Math.max(0, Math.min(window.innerHeight, yNorm * window.innerHeight));
        var range = getWordRangeAtCssPoint(cssX, cssY);
        if (!range) {
            window.clearTextSelection();
            return emptySelectionJson();
        }
        selAnchorRange = range.cloneRange();
        selCurrentRange = range.cloneRange();
        selStartEdgeRange = makeBoundaryRange(range.startContainer, range.startOffset);
        selEndEdgeRange = makeBoundaryRange(range.endContainer, range.endOffset);
        var sel = window.getSelection();
        if (sel) {
            sel.removeAllRanges();
            sel.addRange(range);
        }
        return renderSelectionOverlay(false, 'end');
    } catch (e) {
        return emptySelectionJson();
    }
};

window.extendSelectionToPoint = function(xNorm, yNorm) {
    try {
        if (!selAnchorRange) {
            return window.selectWordAtPoint(xNorm, yNorm);
        }
        var cssX = Math.max(0, Math.min(window.innerWidth, xNorm * window.innerWidth));
        var cssY = Math.max(0, Math.min(window.innerHeight, yNorm * window.innerHeight));
        var focusRange = getWordRangeAtCssPoint(cssX, cssY);
        if (!focusRange) return renderSelectionOverlay(false, 'end');
        var draggingWhich = focusRange.compareBoundaryPoints(Range.START_TO_START, selAnchorRange) < 0 ? 'start' : 'end';
        return applyCombinedRange(selAnchorRange, focusRange, false, draggingWhich);
    } catch (e) {
        return emptySelectionJson();
    }
};

window.dragSelectionHandle = function(which, xNorm, yNorm) {
    try {
        if (!selCurrentRange) return emptySelectionJson();
        var cssX = Math.max(0, Math.min(window.innerWidth, xNorm * window.innerWidth));
        var cssY = Math.max(0, Math.min(window.innerHeight, yNorm * window.innerHeight));
        var focusRange = getWordRangeAtCssPoint(cssX, cssY);
        if (!focusRange) return renderSelectionOverlay(false, which);
        var fixedEdge = which === 'start' ? selEndEdgeRange : selStartEdgeRange;
        if (!fixedEdge) {
            fixedEdge = which === 'start'
                ? makeBoundaryRange(selCurrentRange.endContainer, selCurrentRange.endOffset)
                : makeBoundaryRange(selCurrentRange.startContainer, selCurrentRange.startOffset);
        }
        return applyCombinedRange(fixedEdge, focusRange, false, which);
    } catch (e) {
        return emptySelectionJson();
    }
};

window.finishSelectionDrag = function() {
    try {
        if (!selCurrentRange) {
            var sel = window.getSelection();
            if (sel && sel.rangeCount > 0) {
                selCurrentRange = sel.getRangeAt(0).cloneRange();
            }
        }
        if (!selCurrentRange) {
            hideSelectionOverlay();
            return emptySelectionJson();
        }
        selStartEdgeRange = makeBoundaryRange(selCurrentRange.startContainer, selCurrentRange.startOffset);
        selEndEdgeRange = makeBoundaryRange(selCurrentRange.endContainer, selCurrentRange.endOffset);
        selAnchorRange = null;
        return renderSelectionOverlay(true, null);
    } catch (e) {
        return emptySelectionJson();
    }
};

window.setSelectionEdgeGlow = function(side) {
    try {
        var els = ensureSelectionOverlay();
        if (els.edgeGlowLeft) els.edgeGlowLeft.classList.toggle('active', side === 'left');
        if (els.edgeGlowRight) els.edgeGlowRight.classList.toggle('active', side === 'right');
    } catch (e) {}
};

function findBoundaryWordOnCurrentPage(edge) {
    var vw = Math.max(1, window.innerWidth);
    var vh = Math.max(1, window.innerHeight);
    var xFracs = edge === 'first'
        ? [0.06, 0.14, 0.24, 0.36, 0.50, 0.65, 0.80]
        : [0.92, 0.82, 0.70, 0.56, 0.42, 0.28, 0.14];
    var yFracs = edge === 'first'
        ? [0.08, 0.12, 0.16, 0.22, 0.28, 0.36]
        : [0.90, 0.85, 0.80, 0.74, 0.68, 0.60];
    for (var yi = 0; yi < yFracs.length; yi++) {
        var py = yFracs[yi] * vh;
        for (var xi = 0; xi < xFracs.length; xi++) {
            var px = xFracs[xi] * vw;
            var candidate = getWordRangeAtCssPoint(px, py);
            if (candidate && cleanSelectedText(candidate.toString()).length > 0) {
                return candidate;
            }
        }
    }
    return null;
}

window.turnPagePreservingSelection = function(direction, draggingWhich) {
    try {
        var dir = direction < 0 ? -1 : 1;
        syncViewportMetrics();
        var totalPages = getTotalPages();
        var prevPage = currentLogicalPage;
        var target = dir > 0
            ? (currentLogicalPage < totalPages - 1 ? findNearestNonBlankPage(currentLogicalPage + 1, 1, totalPages) : currentLogicalPage)
            : (currentLogicalPage > 0 ? findNearestNonBlankPage(currentLogicalPage - 1, -1, totalPages) : 0);

        if (target === prevPage) {
            return JSON.stringify({ turned: false, active: !!selCurrentRange });
        }

        applyPageScroll(target, true, dir);
        reportCurrentPosition(currentLogicalPage);

        var edge = dir > 0 ? 'first' : 'last';
        var focusRange = findBoundaryWordOnCurrentPage(edge);
        var effectiveWhich = draggingWhich || (dir > 0 ? 'end' : 'start');

        if (focusRange && selCurrentRange) {
            var fixedEdge = selAnchorRange
                ? selAnchorRange
                : (effectiveWhich === 'start' ? selEndEdgeRange : selStartEdgeRange);
            if (!fixedEdge) {
                fixedEdge = effectiveWhich === 'start'
                    ? makeBoundaryRange(selCurrentRange.endContainer, selCurrentRange.endOffset)
                    : makeBoundaryRange(selCurrentRange.startContainer, selCurrentRange.startOffset);
            }
            var json = applyCombinedRange(fixedEdge, focusRange, false, effectiveWhich);
            try {
                var parsed = JSON.parse(json);
                parsed.turned = true;
                return JSON.stringify(parsed);
            } catch (e2) {
                return json;
            }
        }

        var overlayJson = renderSelectionOverlay(false, effectiveWhich);
        try {
            var parsedOverlay = JSON.parse(overlayJson);
            parsedOverlay.turned = true;
            return JSON.stringify(parsedOverlay);
        } catch (e3) {
            return overlayJson;
        }
    } catch (e) {
        return emptySelectionJson();
    }
};

window.commitTextSelection = function() {
    try {
        var sel = window.getSelection();
        var text = selCurrentRange
            ? cleanSelectedText(selCurrentRange.toString())
            : (sel ? cleanSelectedText(sel.toString()) : '');
        window.clearTextSelection();
        if (text.length > 0 && window.ReaderBridge && window.ReaderBridge.onWordClick) {
            window.ReaderBridge.onWordClick(text);
        }
        return text;
    } catch (e) {
        return '';
    }
};

document.addEventListener('dblclick', function(e) {
    if (window.ReaderBridge && window.ReaderBridge.onWordClick) {
        var range = getWordRangeAtCssPoint(e.clientX, e.clientY);
        if (range) {
            var sel = window.getSelection();
            if (sel) {
                sel.removeAllRanges();
                sel.addRange(range);
            }
            var word = cleanSelectedText(range.toString());
            if (word.length > 0) {
                window.ReaderBridge.onWordClick(word);
            }
        } else {
            var sel2 = window.getSelection();
            var fallbackWord = sel2 ? cleanSelectedText(sel2.toString()) : '';
            if (fallbackWord.length > 0) {
                window.ReaderBridge.onWordClick(fallbackWord);
            }
        }
    }
});

function isDarkHexJs(hex) {
    if (!hex || typeof hex !== 'string') return true;
    var clean = hex.replace('#', '').trim();
    if (clean.length === 3) {
        clean = clean.charAt(0) + clean.charAt(0) + clean.charAt(1) + clean.charAt(1) + clean.charAt(2) + clean.charAt(2);
    }
    if (clean.length !== 6) return true;
    var r = parseInt(clean.substring(0, 2), 16);
    var g = parseInt(clean.substring(2, 4), 16);
    var b = parseInt(clean.substring(4, 6), 16);
    var lum = (0.299 * r + 0.587 * g + 0.114 * b);
    return lum < 128;
}

function normalizeForTtsMatch(raw) {
    if (!raw) return '';
    return String(raw)
        .replace(/[\u00AD\u200B\u200C\u200D\uFEFF]/g, '')
        .replace(/[\r\n\t\u00A0]+/g, ' ')
        .replace(/\s+/g, ' ')
        .trim();
}

window.setTtsHighlightStyle = function(bgRgba, outlineRgba) {
    try {
        window.__nrTtsBg = bgRgba || '';
        window.__nrTtsOutline = outlineRgba || '';
        var styleEl = document.getElementById('dynamic-tts-highlight-styles');
        if (!styleEl) {
            styleEl = document.createElement('style');
            styleEl.id = 'dynamic-tts-highlight-styles';
            document.head.appendChild(styleEl);
        }
        styleEl.innerHTML =
            'mark.nr-tts-active { background-color: ' + bgRgba + ' !important; color: inherit !important; box-shadow: 0 0 0 1px ' + outlineRgba + ' !important; }';
    } catch (e) {}
};

window.clearTtsHighlight = function() {
    try {
        var container = getContainer();
        if (!container) return;
        var marks = container.querySelectorAll('mark.nr-tts-active');
        var parents = [];
        for (var i = 0; i < marks.length; i++) {
            var mark = marks[i];
            var parent = mark.parentNode;
            if (!parent) continue;
            while (mark.firstChild) {
                parent.insertBefore(mark.firstChild, mark);
            }
            parent.removeChild(mark);
            if (parents.indexOf(parent) === -1) {
                parents.push(parent);
            }
        }
        for (var j = 0; j < parents.length; j++) {
            try {
                parents[j].normalize();
            } catch (eNorm) {}
        }
    } catch (e) {}
};

function collectNormalizedTextMap(rootEl) {
    var normChars = [];
    var rawNodes = [];
    var rawOffsets = [];
    var lastWasSpace = true;

    var walker = document.createTreeWalker(rootEl, NodeFilter.SHOW_TEXT, null, false);
    var node;
    while ((node = walker.nextNode())) {
        var parent = node.parentNode;
        var tag = parent && parent.tagName ? parent.tagName.toUpperCase() : '';
        if (tag === 'SCRIPT' || tag === 'STYLE') continue;
        var val = node.nodeValue || '';
        for (var i = 0; i < val.length; i++) {
            var ch = val.charAt(i);
            if (ch === '\u00AD' || ch === '\u200B' || ch === '\u200C' || ch === '\u200D' || ch === '\uFEFF') {
                continue;
            }
            var isWs = (ch === ' ' || ch === '\n' || ch === '\r' || ch === '\t' || ch === '\u00A0' || /\s/.test(ch));
            if (isWs) {
                if (!lastWasSpace) {
                    normChars.push(' ');
                    rawNodes.push(node);
                    rawOffsets.push(i);
                    lastWasSpace = true;
                }
            } else {
                normChars.push(ch);
                rawNodes.push(node);
                rawOffsets.push(i);
                lastWasSpace = false;
            }
        }
    }

    while (normChars.length > 0 && normChars[normChars.length - 1] === ' ') {
        normChars.pop();
        rawNodes.pop();
        rawOffsets.pop();
    }

    return {
        text: normChars.join(''),
        nodes: rawNodes,
        offsets: rawOffsets
    };
}

function findSnippetSpanInMap(map, needle) {
    if (!map || !map.text || !needle) return null;
    var hay = map.text;
    var idx = hay.indexOf(needle);
    if (idx !== -1) {
        return { start: idx, end: idx + needle.length };
    }
    var hayLower = hay.toLowerCase();
    var needleLower = needle.toLowerCase();
    idx = hayLower.indexOf(needleLower);
    if (idx !== -1) {
        return { start: idx, end: idx + needle.length };
    }

    // Fallback: match opening and closing anchors inside the same block
    var words = needleLower.split(' ');
    if (words.length >= 4) {
        var startAnchor = words.slice(0, Math.min(4, words.length)).join(' ');
        var startIdx = hayLower.indexOf(startAnchor);
        if (startIdx !== -1) {
            var endAnchor = words.slice(Math.max(0, words.length - 3)).join(' ');
            var endIdx = hayLower.indexOf(endAnchor, startIdx);
            if (endIdx !== -1 && (endIdx + endAnchor.length - startIdx) <= needle.length * 1.6 + 40) {
                return { start: startIdx, end: endIdx + endAnchor.length };
            }
            var estEnd = Math.min(hay.length, startIdx + needle.length);
            return { start: startIdx, end: estEnd };
        }
    } else if (needleLower.length >= 10) {
        var shortAnchor = needleLower.substring(0, Math.min(28, needleLower.length));
        idx = hayLower.indexOf(shortAnchor);
        if (idx !== -1) {
            return { start: idx, end: Math.min(hay.length, idx + needle.length) };
        }
    }
    return null;
}

function wrapMapSpanWithMark(map, startIdx, endIdx, options) {
    if (!map || endIdx <= startIdx) return null;
    var opts = options || {};
    var clsName = opts.className || 'nr-tts-active';
    var slices = [];
    var curNode = null;
    var curStart = 0;
    var curEnd = 0;

    for (var i = startIdx; i < endIdx; i++) {
        var n = map.nodes[i];
        var off = map.offsets[i];
        if (!n || n.nodeType !== 3) continue;
        if (n === curNode) {
            curEnd = off + 1;
        } else {
            if (curNode) {
                slices.push({ node: curNode, start: curStart, end: curEnd });
            }
            curNode = n;
            curStart = off;
            curEnd = off + 1;
        }
    }
    if (curNode) {
        slices.push({ node: curNode, start: curStart, end: curEnd });
    }
    if (!slices.length) return null;

    var firstMark = null;
    for (var s = slices.length - 1; s >= 0; s--) {
        var sl = slices[s];
        var textNode = sl.node;
        var len = (textNode.nodeValue || '').length;
        var safeStart = Math.max(0, Math.min(len, sl.start));
        var safeEnd = Math.max(safeStart, Math.min(len, sl.end));
        if (safeEnd <= safeStart || !textNode.parentNode) continue;

        var targetNode = textNode;
        if (safeEnd < len) {
            targetNode.splitText(safeEnd);
        }
        if (safeStart > 0) {
            targetNode = targetNode.splitText(safeStart);
        }
        var mark = document.createElement('mark');
        mark.className = clsName;
        if (opts.noteId !== undefined && opts.noteId !== null) {
            mark.setAttribute('data-note-id', String(opts.noteId));
        }
        if (opts.bgColor) {
            mark.style.backgroundColor = opts.bgColor;
        }
        if (opts.borderColor) {
            mark.style.borderBottom = '1.5px solid ' + opts.borderColor;
        }
        targetNode.parentNode.insertBefore(mark, targetNode);
        mark.appendChild(targetNode);
        firstMark = mark;
    }
    return firstMark;
}

window._lastNoteHighlightsJson = '[]';

window.clearNoteHighlights = function() {
    try {
        var existing = document.querySelectorAll('mark.nr-note-hl');
        if (!existing || !existing.length) return;
        var parents = [];
        for (var i = 0; i < existing.length; i++) {
            var mark = existing[i];
            var parent = mark.parentNode;
            if (!parent) continue;
            while (mark.firstChild) {
                parent.insertBefore(mark.firstChild, mark);
            }
            parent.removeChild(mark);
            if (parents.indexOf(parent) === -1) parents.push(parent);
        }
        for (var p = 0; p < parents.length; p++) {
            if (parents[p].normalize) parents[p].normalize();
        }
    } catch (e) {}
};

window.applyNoteHighlights = function(notesJson) {
    try {
        if (typeof notesJson === 'string') {
            window._lastNoteHighlightsJson = notesJson;
        }
        window.clearNoteHighlights();
        var raw = typeof notesJson === 'string' ? JSON.parse(notesJson) : (notesJson || []);
        if (!raw || !raw.length) return 0;

        var blocks = document.querySelectorAll('#content-container p, #content-container h1, #content-container h2, #content-container h3, #content-container h4, #content-container h5, #content-container h6, #content-container blockquote, #content-container li');
        if (!blocks || !blocks.length) return 0;

        var blockOffsets = [];
        for (var b = 0; b < blocks.length; b++) {
            var offAttr = blocks[b].getAttribute('data-offset');
            blockOffsets.push(offAttr !== null ? (parseInt(offAttr, 10) || 0) : null);
        }

        var applied = 0;
        var limit = Math.min(raw.length, 200);
        for (var n = 0; n < limit; n++) {
            var item = raw[n];
            if (!item || !item.text) continue;
            var needle = normalizeForTtsMatch(String(item.text));
            if (!needle || needle.length < 2) continue;

            var targetOffset = Number(item.offset) || 0;
            var bestIdx = 0;
            var minDiff = Infinity;
            for (var i = 0; i < blocks.length; i++) {
                if (blockOffsets[i] !== null) {
                    var diff = Math.abs(blockOffsets[i] - targetOffset);
                    if (diff < minDiff) {
                        minDiff = diff;
                        bestIdx = i;
                    }
                }
            }

            var ordered = [];
            ordered.push(bestIdx);
            var maxR = Math.min(blocks.length, 30);
            for (var r = 1; r <= maxR; r++) {
                if (bestIdx + r < blocks.length) ordered.push(bestIdx + r);
                if (bestIdx - r >= 0) ordered.push(bestIdx - r);
            }

            var wrapped = null;
            for (var k = 0; k < ordered.length; k++) {
                var el = blocks[ordered[k]];
                var map = collectNormalizedTextMap(el);
                if (!map.text) continue;
                var span = findSnippetSpanInMap(map, needle);
                if (span) {
                    wrapped = wrapMapSpanWithMark(map, span.start, span.end, {
                        className: 'nr-note-hl',
                        noteId: item.id,
                        bgColor: item.bg || 'rgba(229,192,123,0.24)',
                        borderColor: item.border || 'rgba(229,192,123,0.72)'
                    });
                    if (wrapped) break;
                }
            }
            if (wrapped) applied++;
        }
        return applied;
    } catch (e) {
        return 0;
    }
};

window.findNoteHighlightAtPoint = function(xNorm, yNorm) {
    try {
        var x = Math.round((Number(xNorm) || 0) * window.innerWidth);
        var y = Math.round((Number(yNorm) || 0) * window.innerHeight);
        var marks = document.querySelectorAll('mark.nr-note-hl');
        for (var i = 0; i < marks.length; i++) {
            var mark = marks[i];
            var rects = mark.getClientRects ? mark.getClientRects() : null;
            if (!rects || !rects.length) continue;
            for (var j = 0; j < rects.length; j++) {
                var rc = rects[j];
                if (x >= rc.left - 3 && x <= rc.right + 3 && y >= rc.top - 4 && y <= rc.bottom + 4) {
                    var idStr = mark.getAttribute('data-note-id');
                    var idNum = parseInt(idStr, 10);
                    if (!isNaN(idNum) && idNum > 0) return idNum;
                }
            }
        }
        return -1;
    } catch (e) {
        return -1;
    }
};

window.findInteractiveAtPoint = function(xNorm, yNorm) {
    try {
        var x = Math.round((Number(xNorm) || 0) * window.innerWidth);
        var y = Math.round((Number(yNorm) || 0) * window.innerHeight);

        var marks = document.querySelectorAll('mark.nr-note-hl');
        for (var i = 0; i < marks.length; i++) {
            var mark = marks[i];
            var rects = mark.getClientRects ? mark.getClientRects() : null;
            if (!rects || !rects.length) continue;
            for (var j = 0; j < rects.length; j++) {
                var rc = rects[j];
                if (x >= rc.left - 3 && x <= rc.right + 3 && y >= rc.top - 4 && y <= rc.bottom + 4) {
                    var idNum = parseInt(mark.getAttribute('data-note-id'), 10);
                    if (!isNaN(idNum) && idNum > 0) {
                        return JSON.stringify({ kind: 'highlight', id: idNum });
                    }
                }
            }
        }

        var notes = document.querySelectorAll('a.footnote-ref, a.noteref, a[href^="#"], .note');
        for (var n = 0; n < notes.length; n++) {
            var el = notes[n];
            var href = el.getAttribute('href') || el.getAttribute('data-note-id') || '';
            if (!href) continue;
            var nRects = el.getClientRects ? el.getClientRects() : null;
            if (!nRects || !nRects.length) continue;
            for (var k = 0; k < nRects.length; k++) {
                var nr = nRects[k];
                if (nr.width <= 0 || nr.height <= 0) continue;
                if (x >= nr.left - 10 && x <= nr.right + 10 && y >= nr.top - 10 && y <= nr.bottom + 10) {
                    var lbl = (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim();
                    return JSON.stringify({ kind: 'footnote', href: href, label: lbl });
                }
            }
        }

        var imgs = document.querySelectorAll('img');
        for (var m = 0; m < imgs.length; m++) {
            var img = imgs[m];
            var irc = img.getBoundingClientRect ? img.getBoundingClientRect() : null;
            if (!irc || irc.width < 24 || irc.height < 24) continue;
            if (x >= irc.left - 4 && x <= irc.right + 4 && y >= irc.top - 4 && y <= irc.bottom + 4) {
                var src = img.getAttribute('src') || img.currentSrc || '';
                if (src) {
                    var alt = (img.getAttribute('alt') || '').trim();
                    return JSON.stringify({ kind: 'image', src: src, alt: alt });
                }
            }
        }

        return JSON.stringify({ kind: 'none' });
    } catch (e) {
        return JSON.stringify({ kind: 'none' });
    }
};

window.highlightTtsSegment = function(snippet, approxOffset) {
    try {
        window.clearTtsHighlight();
        var needle = normalizeForTtsMatch(snippet);
        if (!needle || needle.length < 1) return false;

        var blocks = document.querySelectorAll('#content-container p, #content-container h1, #content-container h2, #content-container h3, #content-container h4, #content-container h5, #content-container h6, #content-container blockquote, #content-container li');
        if (!blocks || !blocks.length) return false;

        var targetOffset = Number(approxOffset) || 0;
        var bestIdx = 0;
        var minDiff = Infinity;
        for (var i = 0; i < blocks.length; i++) {
            var offAttr = blocks[i].getAttribute('data-offset');
            if (offAttr !== null) {
                var offVal = parseInt(offAttr, 10) || 0;
                var diff = Math.abs(offVal - targetOffset);
                if (diff < minDiff) {
                    minDiff = diff;
                    bestIdx = i;
                }
            }
        }

        var orderedIndices = [];
        var maxRadius = Math.min(blocks.length, 40);
        orderedIndices.push(bestIdx);
        for (var r = 1; r <= maxRadius; r++) {
            if (bestIdx + r < blocks.length) orderedIndices.push(bestIdx + r);
            if (bestIdx - r >= 0) orderedIndices.push(bestIdx - r);
        }

        var firstMark = null;
        for (var k = 0; k < orderedIndices.length; k++) {
            var el = blocks[orderedIndices[k]];
            var map = collectNormalizedTextMap(el);
            if (!map.text) continue;
            var span = findSnippetSpanInMap(map, needle);
            if (span) {
                firstMark = wrapMapSpanWithMark(map, span.start, span.end);
                if (firstMark) break;
            }
        }

        if (!firstMark) return false;

        // Ensure highlighted text is on the visible paginated column
        syncViewportMetrics();
        var vp = getViewport();
        var vw = getPageWidth();
        var totalPages = getTotalPages();
        if (vp && vw > 0) {
            var vpRect = vp.getBoundingClientRect();
            var rects = firstMark.getClientRects ? firstMark.getClientRects() : null;
            var mRect = (rects && rects.length > 0) ? rects[0] : firstMark.getBoundingClientRect();
            var absLeft = (mRect.left - vpRect.left) + vp.scrollLeft;
            var targetPage = Math.max(0, Math.min(totalPages - 1, Math.floor((absLeft + 4) / vw)));
            if (targetPage !== currentLogicalPage) {
                var dir = targetPage > currentLogicalPage ? 1 : -1;
                applyPageScroll(targetPage, false, dir);
                reportCurrentPosition(targetPage);
            }
        }
        return true;
    } catch (e) {
        return false;
    }
};

window.clearSearchHighlight = function() {
    try {
        var container = getContainer();
        if (!container) return;
        var marks = container.querySelectorAll('mark.nr-search-active');
        var parents = [];
        for (var i = 0; i < marks.length; i++) {
            var mark = marks[i];
            var parent = mark.parentNode;
            if (!parent) continue;
            while (mark.firstChild) {
                parent.insertBefore(mark.firstChild, mark);
            }
            parent.removeChild(mark);
            if (parents.indexOf(parent) === -1) {
                parents.push(parent);
            }
        }
        for (var j = 0; j < parents.length; j++) {
            try {
                parents[j].normalize();
            } catch (eNorm) {}
        }
    } catch (e) {}
};

window.highlightSearchMatch = function(query, approxOffset, contextSnippet) {
    try {
        window.clearSearchHighlight();
        var needle = normalizeForTtsMatch(query);
        if (!needle || needle.length < 1) return false;
        var contextNeedle = normalizeForTtsMatch(contextSnippet || '');

        var blocks = document.querySelectorAll('#content-container p, #content-container h1, #content-container h2, #content-container h3, #content-container h4, #content-container h5, #content-container h6, #content-container blockquote, #content-container li');
        if (!blocks || !blocks.length) return false;

        var targetOffset = Number(approxOffset) || 0;
        var bestIdx = 0;
        var minDiff = Infinity;
        for (var i = 0; i < blocks.length; i++) {
            var offAttr = blocks[i].getAttribute('data-offset');
            if (offAttr !== null) {
                var offVal = parseInt(offAttr, 10) || 0;
                var diff = Math.abs(offVal - targetOffset);
                if (diff < minDiff) {
                    minDiff = diff;
                    bestIdx = i;
                }
            }
        }

        var orderedIndices = [];
        var maxRadius = Math.min(blocks.length, 40);
        orderedIndices.push(bestIdx);
        for (var r = 1; r <= maxRadius; r++) {
            if (bestIdx + r < blocks.length) orderedIndices.push(bestIdx + r);
            if (bestIdx - r >= 0) orderedIndices.push(bestIdx - r);
        }

        var needleLower = needle.toLowerCase();
        var firstMark = null;
        for (var k = 0; k < orderedIndices.length; k++) {
            var el = blocks[orderedIndices[k]];
            var map = collectNormalizedTextMap(el);
            if (!map.text) continue;
            var hayLower = map.text.toLowerCase();
            var matchStart = -1;

            if (contextNeedle && contextNeedle.length >= needle.length) {
                var ctxLower = contextNeedle.toLowerCase();
                var ctxPos = hayLower.indexOf(ctxLower);
                if (ctxPos !== -1) {
                    var relPos = ctxLower.indexOf(needleLower);
                    if (relPos !== -1) {
                        matchStart = ctxPos + relPos;
                    }
                }
            }

            if (matchStart === -1) {
                matchStart = hayLower.indexOf(needleLower);
            }

            if (matchStart !== -1) {
                firstMark = wrapMapSpanWithMark(map, matchStart, matchStart + needle.length, {
                    className: 'nr-search-active'
                });
                if (firstMark) break;
            }
        }

        if (!firstMark) return false;

        syncViewportMetrics();
        var vp = getViewport();
        var vw = getPageWidth();
        var totalPages = getTotalPages();
        if (vp && vw > 0) {
            var vpRect = vp.getBoundingClientRect();
            var rects = firstMark.getClientRects ? firstMark.getClientRects() : null;
            var mRect = (rects && rects.length > 0) ? rects[0] : firstMark.getBoundingClientRect();
            var absLeft = (mRect.left - vpRect.left) + vp.scrollLeft;
            var targetPage = Math.max(0, Math.min(totalPages - 1, Math.floor((absLeft + 4) / vw)));
            if (targetPage !== currentLogicalPage) {
                var dir = targetPage > currentLogicalPage ? 1 : -1;
                applyPageScroll(targetPage, false, dir);
            }
            reportCurrentPosition(targetPage);
        }
        return true;
    } catch (e) {
        return false;
    }
};

window.addEventListener('load', function() {
    syncViewportMetrics();
    if (__nrConfig.initialTargetOffset > 0) {
        window.scrollToOffset(__nrConfig.initialTargetOffset);
    } else {
        awaitingTargetOffsetScroll = false;
        applyPageScroll(0, true);
        reportCurrentPosition(0);
    }
});
