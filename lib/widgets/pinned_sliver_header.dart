import 'package:flutter/material.dart';

/// Fixed-height pinned [SliverPersistentHeaderDelegate] used to keep compact
/// search bars and tab bars pinned cleanly while tall header cards collapse.
class PinnedSliverHeaderDelegate extends SliverPersistentHeaderDelegate {
  const PinnedSliverHeaderDelegate({
    required this.height,
    required this.child,
  });

  final double height;
  final Widget child;

  @override
  double get minExtent => height;

  @override
  double get maxExtent => height;

  @override
  Widget build(
    BuildContext context,
    double shrinkOffset,
    bool overlapsContent,
  ) {
    return SizedBox(
      height: height,
      child: child,
    );
  }

  @override
  bool shouldRebuild(covariant PinnedSliverHeaderDelegate oldDelegate) {
    return oldDelegate.height != height || oldDelegate.child != child;
  }
}
