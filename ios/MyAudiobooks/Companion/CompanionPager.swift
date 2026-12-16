import SwiftUI
import UIKit

struct CompanionPager: UIViewControllerRepresentable {
    let pictures: [CompanionIndex.Illustration]
    let resources: CompanionResources
    @Binding var position: Int

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIViewController(context: Context) -> UIPageViewController {
        let pages = UIPageViewController(transitionStyle: .scroll, navigationOrientation: .horizontal)
        let coordinator = context.coordinator
        pages.dataSource = coordinator
        pages.delegate = coordinator
        pages.setViewControllers([coordinator.page(position)], direction: .forward, animated: false)
        return pages
    }

    func updateUIViewController(_ pages: UIPageViewController, context: Context) {
        let coordinator = context.coordinator
        coordinator.owner = self
        let visible = (pages.viewControllers?.first as? CompanionZoomPage)?.position ?? 0
        guard !coordinator.transitioning, visible != position, pictures.indices.contains(position) else { return }
        pages.dataSource = coordinator
        pages.setViewControllers([coordinator.page(position)], direction: position > visible ? .forward : .reverse, animated: false)
    }

    @MainActor final class Coordinator: NSObject, UIPageViewControllerDataSource, UIPageViewControllerDelegate {
        var owner: CompanionPager
        var transitioning = false
        init(_ owner: CompanionPager) { self.owner = owner }

        func page(_ position: Int) -> CompanionZoomPage {
            let page = CompanionZoomPage(position: position, picture: owner.pictures[position], resources: owner.resources)
            page.onZoom = { [weak self, weak page] zoomed in
                guard let self, let page, let controller = page.parent as? UIPageViewController,
                      controller.viewControllers?.first === page else { return }
                // At fit scale only the outer pager handles horizontal drags. Zoomed
                // illustrations keep the gesture, including along the two image edges.
                controller.dataSource = zoomed ? nil : self
            }
            return page
        }

        func pageViewController(_ pageViewController: UIPageViewController, viewControllerBefore viewController: UIViewController) -> UIViewController? {
            guard let current = viewController as? CompanionZoomPage, current.position > 0 else { return nil }
            return page(current.position - 1)
        }

        func pageViewController(_ pageViewController: UIPageViewController, viewControllerAfter viewController: UIViewController) -> UIViewController? {
            guard let current = viewController as? CompanionZoomPage, current.position + 1 < owner.pictures.count else { return nil }
            return page(current.position + 1)
        }

        func pageViewController(_ pageViewController: UIPageViewController, willTransitionTo pendingViewControllers: [UIViewController]) {
            transitioning = true
        }

        func pageViewController(_ pageViewController: UIPageViewController, didFinishAnimating finished: Bool,
                                previousViewControllers: [UIViewController], transitionCompleted completed: Bool) {
            transitioning = false
            if let current = pageViewController.viewControllers?.first as? CompanionZoomPage { owner.position = current.position }
        }
    }
}

@MainActor final class CompanionZoomPage: UIViewController, UIScrollViewDelegate {
    let position: Int
    private let picture: CompanionIndex.Illustration
    private let resources: CompanionResources
    private let scroll = UIScrollView()
    private let image = UIImageView()
    private let indicator = UIActivityIndicatorView(style: .large)
    private var loading: Task<Void, Never>?
    private var viewport = CGSize.zero
    private var zoomed = false
    var onZoom: ((Bool) -> Void)?

    init(position: Int, picture: CompanionIndex.Illustration, resources: CompanionResources) {
        self.position = position
        self.picture = picture
        self.resources = resources
        super.init(nibName: nil, bundle: nil)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("Use init(position:picture:resources:)") }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .black
        scroll.delegate = self
        scroll.minimumZoomScale = 1
        scroll.maximumZoomScale = 6
        scroll.panGestureRecognizer.isEnabled = false
        scroll.contentInsetAdjustmentBehavior = .never
        scroll.showsHorizontalScrollIndicator = false
        scroll.showsVerticalScrollIndicator = false
        scroll.frame = view.bounds
        scroll.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view.addSubview(scroll)
        image.contentMode = .scaleAspectFit
        image.isAccessibilityElement = true
        image.accessibilityLabel = picture.description
        image.accessibilityIdentifier = "companion-image-\(picture.id)"
        scroll.addSubview(image)
        let tap = UITapGestureRecognizer(target: self, action: #selector(doubleTap(_:)))
        tap.numberOfTapsRequired = 2
        scroll.addGestureRecognizer(tap)
        view.addSubview(indicator)
        indicator.startAnimating()
        loading = Task { [weak self, resources, picture] in
            let value = try? await resources.image(picture, maximum: 3072)
            guard let self, !Task.isCancelled else { return }
            self.indicator.stopAnimating()
            if let value {
                self.image.image = UIImage(cgImage: value)
            } else {
                self.image.image = UIImage(systemName: "photo.badge.exclamationmark")
                self.image.accessibilityLabel = "Illustration unavailable"
            }
            self.view.setNeedsLayout()
        }
    }

    deinit { loading?.cancel() }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        indicator.center = CGPoint(x: view.bounds.midX, y: view.bounds.midY)
        let bounds = scroll.bounds.size
        guard bounds != viewport, bounds.width > 0, bounds.height > 0 else { return }
        viewport = bounds
        scroll.setZoomScale(1, animated: false)
        let scale = min(bounds.width / CGFloat(picture.width), bounds.height / CGFloat(picture.height))
        image.frame = CGRect(x: 0, y: 0, width: CGFloat(picture.width) * scale, height: CGFloat(picture.height) * scale)
        scroll.contentSize = image.bounds.size
        centerImage()
    }

    private func centerImage() {
        let dx = max(0, (scroll.bounds.width - scroll.contentSize.width) / 2)
        let dy = max(0, (scroll.bounds.height - scroll.contentSize.height) / 2)
        scroll.contentInset = UIEdgeInsets(top: dy, left: dx, bottom: dy, right: dx)
    }

    @objc private func doubleTap(_ tap: UITapGestureRecognizer) {
        if zoomed { scroll.setZoomScale(1, animated: true); return }
        let point = tap.location(in: image)
        let target = CGSize(width: scroll.bounds.width / 2.5, height: scroll.bounds.height / 2.5)
        scroll.zoom(to: CGRect(x: point.x - target.width / 2, y: point.y - target.height / 2,
                               width: target.width, height: target.height), animated: true)
    }

    func viewForZooming(in scrollView: UIScrollView) -> UIView? { image }

    func scrollViewDidZoom(_ scrollView: UIScrollView) {
        centerImage()
        let isZoomed = scrollView.zoomScale > 1.001
        guard isZoomed != zoomed else { return }
        zoomed = isZoomed
        scrollView.panGestureRecognizer.isEnabled = isZoomed
        onZoom?(isZoomed)
    }
}
