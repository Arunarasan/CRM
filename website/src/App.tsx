import { Suspense, lazy } from 'react'
import { Routes, Route, Navigate, useParams } from 'react-router-dom'
import { PublicLayout } from '@/components/layout/PublicLayout'
import { getProduct } from '@/data/products'

const Home = lazy(() => import('@/pages/Home'))
const Services = lazy(() => import('@/pages/Services'))
const ServiceDetail = lazy(() => import('@/pages/ServiceDetail'))
const Portfolio = lazy(() => import('@/pages/Portfolio'))
const PortfolioDetail = lazy(() => import('@/pages/PortfolioDetail'))
const Products = lazy(() => import('@/pages/Products'))
const CategoryProducts = lazy(() => import('@/pages/CategoryProducts'))
const Materials = lazy(() => import('@/pages/Materials'))
const MaterialDetail = lazy(() => import('@/pages/MaterialDetail'))
const About = lazy(() => import('@/pages/About'))
const Contact = lazy(() => import('@/pages/Contact'))
const Consultation = lazy(() => import('@/pages/Consultation'))
const DesignStudio = lazy(() => import('@/pages/DesignStudio'))
const ProductDetail = lazy(() => import('@/pages/ProductDetail'))
const Legal = lazy(() => import('@/pages/Legal'))
const NotFound = lazy(() => import('@/pages/NotFound'))

// Public, no-login project tracking (link-only). Replaces the old login-based customer portal.
const TrackProject = lazy(() => import('@/pages/TrackProject'))

// Public, no-login quotation link sent with the PDF by the CRM's "Share Quote" (link-only).
const ViewQuote = lazy(() => import('@/pages/ViewQuote'))
const ViewInvoice = lazy(() => import('@/pages/ViewInvoice'))

// Public, no-login employee review (personal QR link → capture + Google redirect).
const ReviewEmployee = lazy(() => import('@/pages/ReviewEmployee'))

// Sign-in is retained as the staff door to the CRM (the customer portal itself is retired).
const Login = lazy(() => import('@/pages/Login'))
const ForgotPassword = lazy(() => import('@/pages/ForgotPassword'))

/** Redirect legacy /shop/:slug deep links to the new category → product path. */
function LegacyProductRedirect() {
  const { slug = '' } = useParams()
  const product = getProduct(slug)
  return <Navigate to={product ? `/products/${product.categorySlug}/${product.slug}` : '/products'} replace />
}

/** Redirect legacy /collection/:slug category links to the new /products/:category path. */
function LegacyCollectionRedirect() {
  const { slug = '' } = useParams()
  return <Navigate to={slug ? `/products/${slug}` : '/products'} replace />
}

const PageLoader = () => (
  <div className="flex min-h-[60vh] items-center justify-center">
    <div className="h-10 w-10 animate-spin rounded-full border-2 border-forest/20 border-t-gold" />
  </div>
)

export default function App() {
  return (
    <Suspense fallback={<PageLoader />}>
      <Routes>
        {/* Public, no-login project tracking (standalone, own chrome) */}
        <Route path="track/:token" element={<TrackProject />} />

        {/* Public, no-login quotation link (standalone, own chrome) */}
        <Route path="q/:token" element={<ViewQuote />} />
        {/* Customer invoice link sent from the CRM — no login, read-only, printable */}
        <Route path="invoice/:token" element={<ViewInvoice />} />

        {/* Public, no-login employee review via personal QR (standalone, own chrome) */}
        <Route path="r/:token" element={<ReviewEmployee />} />

        {/* Sign-in (full-screen, outside public chrome) — the staff door to the CRM */}
        <Route path="login" element={<Login />} />
        <Route path="forgot-password" element={<ForgotPassword />} />

        {/* Public website */}
        <Route element={<PublicLayout />}>
          <Route index element={<Home />} />
          <Route path="services" element={<Services />} />
          <Route path="services/:slug" element={<ServiceDetail />} />
          <Route path="portfolio" element={<Portfolio />} />
          <Route path="portfolio/:slug" element={<PortfolioDetail />} />
          <Route path="products" element={<Products />} />
          <Route path="products/:category" element={<CategoryProducts />} />
          <Route path="products/:category/:slug" element={<ProductDetail />} />
          <Route path="materials" element={<Materials />} />
          <Route path="materials/:slug" element={<MaterialDetail />} />
          <Route path="design-studio" element={<DesignStudio />} />
          <Route path="about" element={<About />} />
          <Route path="contact" element={<Contact />} />
          <Route path="consultation" element={<Consultation />} />
          {/* Legacy shop redirects → catalog */}
          <Route path="shop" element={<Navigate to="/products" replace />} />
          <Route path="shop/:slug" element={<LegacyProductRedirect />} />
          {/* Legacy /collection/:slug category links → /products/:category */}
          <Route path="collection" element={<Navigate to="/products" replace />} />
          <Route path="collection/:slug" element={<LegacyCollectionRedirect />} />
          <Route path="cart" element={<Navigate to="/products" replace />} />
          <Route path="checkout" element={<Navigate to="/products" replace />} />
          <Route path="wishlist" element={<Navigate to="/products" replace />} />
          {/* Retired customer portal + self-signup → home (tracking is now link-only, no login) */}
          <Route path="register" element={<Navigate to="/" replace />} />
          <Route path="portal/*" element={<Navigate to="/" replace />} />
          <Route path="privacy" element={<Legal doc="privacy" />} />
          <Route path="terms" element={<Legal doc="terms" />} />
          <Route path="refund" element={<Legal doc="refund" />} />
          <Route path="*" element={<NotFound />} />
        </Route>
      </Routes>
    </Suspense>
  )
}
